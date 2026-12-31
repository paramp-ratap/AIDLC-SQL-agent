"""Verify the same packaged Docker release locally (512 MiB), or against a real URL."""
# Learning walkthrough: Verifies the packaged Docker or hosted release end to end: health, API authorization, exact result digest, paired modes and real browser interaction.
import argparse
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import sys
import time
from urllib.error import HTTPError, URLError
from urllib.parse import quote
from urllib.request import Request, urlopen
import uuid

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "infra"))
from load_catalog_data import operations_fixture

ARTIFACTS = ROOT / "benchmarks/runs/cloud"
EVIDENCE = """SELECT a.asset_id,a.region,e.event_id,e.cost,s.temperature_c,s.active
FROM ops_pg.operations.assets a JOIN ops_mysql.operations.service_events e ON a.asset_id=e.asset_id
JOIN ops_mongo.operations.asset_signals s ON a.asset_id=s.asset_id
WHERE a.criticality>=3 AND e.duration_minutes>60 AND s.temperature_c>=75 AND s.active=TRUE
ORDER BY a.asset_id,e.event_id"""
SUMMARY = """SELECT a.region,COUNT(*) AS evidence_count,SUM(e.cost) AS total_cost
FROM ops_pg.operations.assets a JOIN ops_mysql.operations.service_events e ON a.asset_id=e.asset_id
JOIN ops_mongo.operations.asset_signals s ON a.asset_id=s.asset_id
WHERE a.criticality>=3 AND e.duration_minutes>60 AND s.temperature_c>=75 AND s.active=TRUE
GROUP BY a.region ORDER BY a.region"""
EXPECTED_SUMMARY = [["east", "31", "18079.89"], ["north", "35", "19025.19"], ["south", "35", "19336.18"], ["west", "38", "20303.40"]]


def read_env(path):
    return {key: value for line in path.read_text(encoding="utf-8-sig").splitlines()
            if "=" in line for key, value in [line.split("=", 1)] if re.fullmatch(r"[A-Z][A-Z0-9_]*", key)}


def request(base, method, path, token=None, body=None, key=None, expected=200, raw=False, return_status=False):
    headers = {"Authorization": "Bearer " + token} if token else {}
    if body is not None:
        headers["Content-Type"] = "application/json"
    if key:
        headers["Idempotency-Key"] = key
    req = Request(base + path, data=json.dumps(body).encode() if body is not None else None, headers=headers, method=method)
    try:
        with urlopen(req, timeout=40) as response:
            status, content = response.status, response.read()
    except HTTPError as response:
        status, content = response.code, response.read()
    if status not in (expected if isinstance(expected, tuple) else (expected,)):
        raise AssertionError(f"{method} {path}: expected {expected}, got {status}")
    result = content.decode() if raw else json.loads(content)
    return (status, result) if return_status else result


def wait_health(base, container=None):
    start = time.perf_counter()
    while time.perf_counter() - start < 150:
        if container and docker("inspect", "--format", "{{.State.Running}}", container) != "true":
            raise RuntimeError("Release container exited during startup; see ignored container.log")
        try:
            if request(base, "GET", "/v1/healthz")["status"] == "UP":
                return round((time.perf_counter() - start) * 1000)
        except (URLError, TimeoutError, ConnectionError, AssertionError, ValueError):
            time.sleep(1)
    raise TimeoutError("Release did not become healthy")


def verification(base, values, local=False, container=None, groq=False):
    primary, reviewer = values["FQE_API_TOKEN"], values["FQE_REVIEWER_TOKEN"]
    startup = wait_health(base, container)
    if values.get("RENDER_GIT_COMMIT"):
        assert request(base, "GET", "/v1/healthz")["commit"] == values["RENDER_GIT_COMMIT"]
    html = request(base, "GET", "/", raw=True)
    asset = re.search(r'src="(/assets/[^\"]+\.js)"', html)
    assert asset and "Federate" in html
    assert len(request(base, "GET", asset.group(1), raw=True)) > 10000
    assert request(base, "GET", "/v1/catalog", expected=401)["code"] == "UNAUTHORIZED"
    catalog = request(base, "GET", "/v1/catalog", primary)
    assert {table["name"] for table in catalog} == {"ops_pg.operations.assets", "ops_pg.operations.maintenance_windows", "ops_mysql.operations.service_events", "ops_mongo.operations.asset_signals"}
    capacity = request(base, "GET", "/v1/health", primary)["capacity"]
    assert capacity["activeLimit"] == 1 and capacity["queuedLimit"] == 4
    expected = operations_fixture()[3]

    def submit(sql, mode, token=primary, key=None, expected_status=202):
        return request(base, "POST", "/v1/queries", token, {"sql":sql,"mode":mode,"timeoutSeconds":30}, key=key, expected=expected_status)

    def execute(sql, mode, oracle, key=None):
        began = time.perf_counter()
        accepted = submit(sql, mode, key=key)
        job_id = accepted["queryId"]
        for _ in range(150):
            job = request(base, "GET", f"/v1/queries/{job_id}", primary)
            if job["state"] == "SUCCEEDED": break
            if job["state"] not in ("QUEUED", "RUNNING", "CANCELLING"):
                raise AssertionError(f"Job reached {job['state']}")
            time.sleep(.5)
        else: raise TimeoutError("Query did not finish")
        rows, offset = [], 0
        while offset is not None:
            page = request(base,"GET",f"/v1/queries/{job_id}/results?limit=50&offset={offset}",primary)
            rows.extend(page["rows"])
            offset = page["nextOffset"]
        assert rows == oracle
        plan = request(base, "GET", f"/v1/queries/{job_id}/plan", primary)
        assert request(base, "GET", f"/v1/queries/{job_id}", reviewer, expected=404)["code"] == "NOT_FOUND"
        return {"id":job_id,"rows":len(rows),"wallMillis":round((time.perf_counter()-began)*1000),"sha256":page["sha256"],"metrics":plan["metrics"]}

    baseline = execute(EVIDENCE, "BASELINE", expected)
    optimized = execute(EVIDENCE, "OPTIMIZED", expected)
    assert baseline["sha256"] == optimized["sha256"]
    key = uuid.uuid4().hex
    summary = execute(SUMMARY, "OPTIMIZED", EXPECTED_SUMMARY, key)
    replay = submit(SUMMARY, "OPTIMIZED", key=key, expected_status=200)
    assert replay["queryId"] == summary["id"] and replay["replay"]
    if local and not groq:
        assert request(base,"POST","/v1/agent/plan",primary,{"question":"Show assets"}, expected=503)["code"] == "SERVICE_UNAVAILABLE"
    agent = None
    if groq:
        question = ("From ops_pg.operations.assets a, join ops_mysql.operations.service_events e and "
                    "ops_mongo.operations.asset_signals s on asset_id. Filter a.criticality >= 3, "
                    "e.duration_minutes > 60, s.temperature_c >= 75 and s.active = TRUE. "
                    "Return a.region, COUNT(*) as evidence_count, SUM(e.cost) as total_cost, "
                    "grouped and sorted ascending by a.region.")
        start = time.perf_counter()
        proposal = request(base,"POST","/v1/agent/plan",primary,{"question":question})
        assert proposal["status"] == "READY" and proposal["sql"]
        agent = {"model":proposal["model"],"planningMillis":round((time.perf_counter()-start)*1000),
                 "attempts":len(proposal["attempts"]),"execution":execute(proposal["sql"],"OPTIMIZED",EXPECTED_SUMMARY)}
        print(json.dumps({"agentModel":agent["model"],"agentPlanningMillis":agent["planningMillis"],"exactGroups":agent["execution"]["rows"]}),flush=True)
    if local:
        assert submit(SUMMARY,"OPTIMIZED", expected_status=429)["code"] == "QUEUE_FULL"
    report = {"base":base,"readyMillis":startup,"catalogTables":len(catalog),"baseline":baseline,"optimized":optimized,"summary":summary,"agent":agent}
    if values.get("RENDER_GIT_COMMIT"):
        report["commit"] = values["RENDER_GIT_COMMIT"]
    print(json.dumps({"readyMillis":startup,"rows":len(expected),"baselineMillis":baseline["wallMillis"],"optimizedMillis":optimized["wallMillis"],"groupedRows":summary["rows"],"equalDigests":True}), flush=True)
    return report


def browser(base, values):
    env = os.environ.copy()
    env.update(FQE_RELEASE_URL=base,FQE_REVIEWER_TOKEN=values["FQE_REVIEWER_TOKEN"])
    if Path(r"C:\Program Files\Google\Chrome\Application\chrome.exe").is_file():
        env.setdefault("FQE_BROWSER_CHANNEL", "chrome")
    subprocess.run(["npm.cmd" if os.name=="nt" else "npm", "exec", "--", "playwright", "test", "--config=playwright.release.config.ts"],cwd=ROOT/"frontend",env=env,check=True)


def docker(*args):
    return subprocess.run(["docker",*args],check=True,capture_output=True,text=True).stdout.strip()


def local_release(neon=False, groq=False, cloud_jdbc=False):
    suffix = uuid.uuid4().hex[:10]
    database = "fqe_release_" + suffix
    container = "fqe-release-" + suffix
    values = read_env(ROOT/"infra/.env")
    values["FQE_API_TOKEN"], values["FQE_REVIEWER_TOKEN"] = secrets.token_hex(32), secrets.token_hex(32)
    values.update(FQE_METADATA_JDBC_URL=f"jdbc:postgresql://orders:5432/{database}?sslmode=disable", FQE_METADATA_USERNAME="fqe_job_writer",
                  FQE_POSTGRES_JDBC_URL="jdbc:postgresql://orders:5432/fqe_demo?sslmode=disable", FQE_POSTGRES_USERNAME="fqe_reader",
                  FQE_MYSQL_JDBC_URL="jdbc:mysql://payments:3306/operations?sslMode=REQUIRED", FQE_MYSQL_USERNAME="fqe_reader",
                  FQE_MONGO_URI=f"mongodb://fqe_reader:{quote(values['FQE_MONGO_READER_PASSWORD'],safe='')}@reviews:27017/operations?authSource=operations",
                  FQE_DAILY_QUERY_LIMIT="3")
    if neon or cloud_jdbc:
        cloud = read_env(ROOT/"infra/cloud/.env.runtime")
        for key in ("FQE_METADATA_JDBC_URL", "FQE_METADATA_USERNAME", "FQE_METADATA_PASSWORD", "FQE_POSTGRES_JDBC_URL", "FQE_POSTGRES_USERNAME", "FQE_POSTGRES_READER_PASSWORD", "FQE_API_TOKEN", "FQE_REVIEWER_TOKEN"):
            values[key] = cloud[key]
        values["FQE_DAILY_QUERY_LIMIT"] = "25"
    if cloud_jdbc:
        for key in ("FQE_MYSQL_JDBC_URL", "FQE_MYSQL_USERNAME", "FQE_MYSQL_READER_PASSWORD"):
            values[key] = cloud[key]
    keys = ("FQE_METADATA_JDBC_URL","FQE_METADATA_USERNAME","FQE_METADATA_PASSWORD","FQE_POSTGRES_JDBC_URL","FQE_POSTGRES_USERNAME","FQE_POSTGRES_READER_PASSWORD","FQE_MYSQL_JDBC_URL","FQE_MYSQL_USERNAME","FQE_MYSQL_READER_PASSWORD","FQE_MONGO_URI","FQE_API_TOKEN","FQE_REVIEWER_TOKEN","FQE_DAILY_QUERY_LIMIT")
    if os.environ.get("RENDER_GIT_COMMIT"):
        values["RENDER_GIT_COMMIT"] = os.environ["RENDER_GIT_COMMIT"]
        keys += ("RENDER_GIT_COMMIT",)
    if groq:
        if not os.environ.get("FQE_GROQ_API_KEY"): raise ValueError("FQE_GROQ_API_KEY is required for live Groq test")
        values.update(FQE_MODEL_PROVIDER="groq",FQE_GROQ_API_KEY=os.environ["FQE_GROQ_API_KEY"])
        keys += ("FQE_MODEL_PROVIDER","FQE_GROQ_API_KEY")
        if not (neon or cloud_jdbc): values["FQE_DAILY_QUERY_LIMIT"] = "4"
    envfile = ARTIFACTS/f".env.local-{suffix}"
    envfile.write_text("".join(f"{key}={values[key]}\n" for key in keys), encoding="utf-8")
    created = False
    try:
        if not (neon or cloud_jdbc):
            docker("exec","fqe-local-orders-1","psql","-U","fqe_admin","-d","postgres","-v","ON_ERROR_STOP=1","-c",f"CREATE DATABASE {database} OWNER fqe_job_writer")
            created = True
        with socket.socket() as sock:
            sock.bind(("127.0.0.1",0)); port=sock.getsockname()[1]
        docker("run","-d","--name",container,"--memory=512m","--memory-swap=512m","--cpus=.5","--network","fqe-local_default","-p",f"127.0.0.1:{port}:10000","--env-file",str(envfile),"fqe-cloud:unit13")
        base=f"http://127.0.0.1:{port}"
        report=verification(base,values,local=not (neon or cloud_jdbc),container=container,groq=groq)
        browser(base,values)
        peak=int(docker("exec",container,"cat","/sys/fs/cgroup/memory.peak"))
        report["cgroupPeakBytes"]=peak
        report["configuredLimitBytes"]=512*1024*1024
        assert peak < report["configuredLimitBytes"]
        report["containerUser"]=docker("exec",container,"id","-u")
        assert report["containerUser"]!="0"
        print(f"512 MiB container cgroup peak: {peak / 1024**2:.2f} MiB; browser passed; non-root user verified.", flush=True)
        (ARTIFACTS/("cloud-jdbc-release.json" if cloud_jdbc else "groq-release.json" if groq else "neon-mixed-release.json" if neon else "local-release.json")).write_text(json.dumps(report,indent=2),encoding="utf-8")
    finally:
        try:
            (ARTIFACTS/"container.log").write_text(docker("logs",container),encoding="utf-8")
        except subprocess.CalledProcessError: pass
        subprocess.run(["docker","rm","-f",container],capture_output=True)
        if created and re.fullmatch(r"fqe_release_[0-9a-f]{10}",database):
            docker("exec","fqe-local-orders-1","psql","-U","fqe_admin","-d","postgres","-v","ON_ERROR_STOP=1","-c",f"DROP DATABASE {database}")
        envfile.unlink(missing_ok=True)


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--url",help="Verified deployed HTTPS URL; omit for constrained local container")
    parser.add_argument("--neon", action="store_true", help="Use real Neon sources/metadata with the local MySQL and MongoDB fixtures")
    parser.add_argument("--cloud-jdbc", action="store_true", help="Use real Neon and TiDB with the local MongoDB fixture")
    parser.add_argument("--groq", action="store_true", help="Verify a real hosted AI proposal and exact aggregate execution")
    args=parser.parse_args()
    ARTIFACTS.mkdir(parents=True,exist_ok=True)
    if args.url:
        base=args.url.rstrip("/")
        if not base.startswith("https://"): raise ValueError("Deployed release must use HTTPS")
        values=read_env(ROOT/"infra/cloud/.env.runtime")
        report=verification(base,values,groq=args.groq)
        browser(base,values)
        (ARTIFACTS/"hosted-release.json").write_text(json.dumps(report,indent=2),encoding="utf-8")
    else: local_release(neon=args.neon,groq=args.groq,cloud_jdbc=args.cloud_jdbc)


if __name__=="__main__":
    main()
