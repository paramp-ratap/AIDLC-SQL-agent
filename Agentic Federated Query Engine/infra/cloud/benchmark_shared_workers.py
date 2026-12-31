"""Benchmark distinct JVMs against one isolated PostgreSQL job store and real local sources."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
import json
import os
import secrets
import statistics
from threading import Thread
import time
from urllib.parse import quote
import uuid

from verify_recovery import MongoProxy
from verify_release import ARTIFACTS, ROOT, SUMMARY, EXPECTED_SUMMARY, docker, read_env
from verify_api import ApiProcess, get_rows


def benchmark(api, batches=7):
    samples = []
    peak = 0
    with ThreadPoolExecutor(max_workers=6) as clients:
        def execute(_):
            query_id = api.submit(SUMMARY)["queryId"]
            job = api.wait_state(query_id)
            assert job["state"] == "SUCCEEDED"
            assert get_rows(api, query_id)[0] == EXPECTED_SUMMARY
            return query_id, job["startedAt"], job["finishedAt"]

        for index in range(batches + 2):
            start = time.perf_counter()
            jobs = list(clients.map(execute, range(6)))
            elapsed = (time.perf_counter() - start) * 1000
            assert len({job[0] for job in jobs}) == 6
            # Sort datetime objects rather than strings because fractional-second precision may vary.
            events = sorted((datetime.fromisoformat(stamp), delta)
                            for _, begun, finished in jobs for stamp, delta in ((begun, 1), (finished, -1)))
            active = 0
            for _, delta in events:
                active += delta
                peak = max(peak, active)
                assert active <= 2
            if index >= 2:
                samples.append(round(elapsed, 2))
    assert peak == 2
    return {"peakActive": peak, "batchMillis": samples, "medianMillis": statistics.median(samples),
            "jobsPerSecond": round(6000 / statistics.median(samples), 2)}


def main():
    database = "fqe_workers_" + uuid.uuid4().hex[:10]
    values = read_env(ROOT / "infra/.env")
    settings = {key: values[key] for key in ("FQE_METADATA_PASSWORD", "FQE_POSTGRES_READER_PASSWORD",
                                            "FQE_MYSQL_READER_PASSWORD", "FQE_MONGO_READER_PASSWORD")}
    password = quote(settings["FQE_MONGO_READER_PASSWORD"], safe="")
    settings.update(FQE_API_TOKEN=secrets.token_hex(32), FQE_REVIEWER_TOKEN=secrets.token_hex(32),
                    FQE_CATALOG_FILE=str(ROOT / "infra/cloud/catalog.json"), FQE_MODEL_PROVIDER="disabled",
                    FQE_METADATA_JDBC_URL=f"jdbc:postgresql://127.0.0.1:15432/{database}?sslmode=disable",
                    FQE_METADATA_USERNAME="fqe_job_writer", FQE_POSTGRES_USERNAME="fqe_reader",
                    FQE_POSTGRES_JDBC_URL="jdbc:postgresql://127.0.0.1:15432/fqe_demo?sslmode=disable",
                    FQE_MYSQL_USERNAME="fqe_reader",
                    FQE_MYSQL_JDBC_URL="jdbc:mysql://127.0.0.1:13306/operations?sslMode=REQUIRED",
                    FQE_ACTIVE_LIMIT="2", FQE_QUEUED_LIMIT="8", FQE_DAILY_QUERY_LIMIT="0",
                    FQE_RETENTION_HOURS="0", FQE_SHARED_WORKERS="true", FQE_METADATA_POOL_SIZE="6")
    children = []
    proxy = MongoProxy()
    listener = Thread(target=proxy.serve_forever, daemon=True)
    listener.start()

    def start(workers, port=17017):
        os.environ.update(settings, FQE_LOCAL_WORKERS=str(workers),
                          FQE_MONGO_URI=f"mongodb://fqe_reader:{password}@127.0.0.1:{port}/operations?authSource=operations")
        api = ApiProcess()
        children.append(api)
        api.start()
        return api

    created = False
    try:
        docker("exec", "fqe-local-orders-1", "psql", "-U", "fqe_admin", "-d", "postgres",
               "-v", "ON_ERROR_STOP=1", "-c", f"CREATE DATABASE {database} OWNER fqe_job_writer")
        created = True
        one = start(2)
        report = {"oneProcessTwoWorkers": benchmark(one)}
        one.stop()
        first = start(1)
        second = start(1)
        report["twoProcessesOneWorkerEach"] = benchmark(first)
        # Different JVMs see the same durable result and deduplicate the same owner key.
        key = uuid.uuid4().hex
        job = first.submit(SUMMARY, key=key)["queryId"]
        assert second.submit(SUMMARY, key=key, expected=200)["queryId"] == job
        assert second.wait_state(job)["state"] == "SUCCEEDED"
        assert get_rows(second, job)[0] == EXPECTED_SUMMARY
        first.stop()
        second.stop()

        blocked = start(1, proxy.server_address[1])
        observer = start(0)
        assert observer.call("GET", "/v1/workers/health")["localWorkerId"] is None
        observer.call("GET", "/v1/workers/health", token=None, expected=401)
        observer.call("GET", "/v1/workers/health", token=os.environ["FQE_REVIEWER_TOKEN"], expected=403)
        proxy.forwarding.clear()
        cancelled = blocked.submit(SUMMARY, timeout=20)["queryId"]
        blocked.wait_state(cancelled, {"RUNNING"})
        before = time.perf_counter()
        assert observer.call("POST", f"/v1/queries/{cancelled}/cancel")["state"] in {"CANCELLING", "CANCELLED"}
        assert observer.wait_state(cancelled)["state"] == "CANCELLED"
        observer.call("GET", f"/v1/queries/{cancelled}/results", expected=409)
        report["remoteCancellationMillis"] = round((time.perf_counter() - before) * 1000, 2)
        observer.stop()

        recovery = []
        for trial in range(3):
            if trial:
                proxy.forwarding.set()
                blocked = start(1, proxy.server_address[1])
                proxy.forwarding.clear()
            key = uuid.uuid4().hex
            orphan = blocked.submit(SUMMARY, timeout=30, key=key)["queryId"]
            blocked.wait_state(orphan, {"RUNNING"})
            initial = blocked.call("GET", "/v1/workers/health")
            victim_id = initial["localWorkerId"]
            first_heartbeat = next(row["lastHeartbeatAt"] for row in initial["workers"]
                                   if row["workerId"] == victim_id)
            survivor = start(1)
            warm = survivor.submit(SUMMARY)["queryId"]
            assert survivor.wait_state(warm)["state"] == "SUCCEEDED"
            assert get_rows(survivor, warm)[0] == EXPECTED_SUMMARY
            assert survivor.status(orphan)["state"] == "RUNNING"
            nodes = survivor.call("GET", "/v1/workers/health")
            survivor_id = nodes["localWorkerId"]
            assert survivor_id != victim_id
            victim = next(row for row in nodes["workers"] if row["workerId"] == victim_id)
            assert victim["status"] == "HEALTHY" and victim["activeHandles"] == 1
            assert datetime.fromisoformat(victim["lastHeartbeatAt"]) > datetime.fromisoformat(first_heartbeat)
            # The second JVM is live and its poll loop is active before the fault is injected.
            before = time.perf_counter()
            blocked.stop(abrupt=True)
            stale_millis = completion_millis = None
            while (time.perf_counter() - before < 15
                   and (stale_millis is None or completion_millis is None)):
                nodes = survivor.call("GET", "/v1/workers/health")["workers"]
                assert next(row for row in nodes if row["workerId"] == survivor_id)["status"] == "HEALTHY"
                victim = next(row for row in nodes if row["workerId"] == victim_id)
                if stale_millis is None and victim["status"] == "STALE":
                    stale_millis = (time.perf_counter() - before) * 1000
                job_state = survivor.status(orphan)["state"]
                assert job_state in {"QUEUED", "RUNNING", "SUCCEEDED"}, job_state
                if completion_millis is None and job_state == "SUCCEEDED":
                    completion_millis = (time.perf_counter() - before) * 1000
                if stale_millis is None or completion_millis is None:
                    time.sleep(.05)
            assert stale_millis is not None and completion_millis is not None
            assert survivor.submit(SUMMARY, timeout=30, key=key, expected=200)["queryId"] == orphan
            assert get_rows(survivor, orphan)[0] == EXPECTED_SUMMARY
            report_row = docker("exec", "fqe-local-orders-1", "psql", "-U", "fqe_admin", "-d", database,
                                "-At", "-v", "ON_ERROR_STOP=1", "-c",
                                f"SELECT attempt,(SELECT count(*) FROM query_results WHERE job_id=j.id) "
                                f"FROM query_jobs j WHERE id='{uuid.UUID(orphan)}'")
            assert report_row.strip() == "2|1", report_row
            recovery.append({"killToStaleMillis": round(stale_millis, 2),
                             "killToSuccessMillis": round(completion_millis, 2)})
            before_metrics = survivor.call("GET", "/v1/workers/metrics")
            assert before_metrics["retriedJobs"] == trial + 1
            assert before_metrics["queueSamples"] <= before_metrics["jobs"] <= 100
            assert 0 <= before_metrics["queueMedianMillis"] <= before_metrics["queueP95Millis"]
            assert survivor.call("GET", "/v1/workers/metrics", token=os.environ["FQE_REVIEWER_TOKEN"])["jobs"] == 0
            report["workerMetrics"] = before_metrics
            survivor.stop()
        report["crashRecovery"] = recovery
        report["workerStaleMedianMillis"] = statistics.median(x["killToStaleMillis"] for x in recovery)
        report["crashRecoveryMedianMillis"] = statistics.median(x["killToSuccessMillis"] for x in recovery)
        ARTIFACTS.mkdir(parents=True, exist_ok=True)
        (ARTIFACTS / "local-shared-workers.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
        print(json.dumps(report), flush=True)
    finally:
        for api in reversed(children):
            if not api.log.closed:
                api.stop()
        proxy.forwarding.set()
        proxy.shutdown()
        proxy.server_close()
        listener.join(timeout=5)
        if created:
            docker("exec", "fqe-local-orders-1", "psql", "-U", "fqe_admin", "-d", "postgres",
                   "-v", "ON_ERROR_STOP=1", "-c", f"DROP DATABASE {database}")


if __name__ == "__main__":
    main()
