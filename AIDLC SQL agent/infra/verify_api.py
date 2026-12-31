"""Black-box HTTP verification, benchmarks and abrupt-restart checks for the local Spring API."""
# Learning walkthrough: HTTP integration harness starts a Java child process, polls durable jobs, checks checksums and exercises concurrency and restart recovery.

from datetime import datetime
import hashlib
import json
import os
from pathlib import Path
import socket
import statistics
import subprocess
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen
import uuid


ROOT = Path(__file__).resolve().parents[1]
JAR = ROOT / "backend/target/federated-query-engine-0.1.0-SNAPSHOT.jar"
LOG_DIR = ROOT / "benchmarks/runs/api"
HISTORICAL = """
SELECT o.order_id,p.payment_seq,r.record_id,p.amount,r.rating
FROM pg.commerce.olist_orders o JOIN mysql.billing.olist_payments p ON o.order_id=p.order_id
JOIN mongo.feedback.olist_reviews r ON o.order_id=r.order_id
WHERE o.status='delivered' AND o.delivered_date>o.estimated_delivery_date AND p.amount>0 AND r.rating<=2
ORDER BY o.order_id,p.payment_seq,r.record_id
""".strip()
FIXTURE = """
SELECT o.order_id,p.payment_seq,p.amount
FROM pg.commerce.orders o JOIN mysql.billing.payments p ON o.order_id=p.order_id
WHERE o.status='delivered' AND o.delivered_date>o.estimated_delivery_date AND p.amount>0
ORDER BY o.order_id,p.payment_seq
""".strip()
EXPECTED_FIXTURE = [["A101", "1", "500.00"], ["A101", "2", "250.00"], ["C103", "2", "1500.00"]]
EVIDENCE_SHA = "fb2a5c10ecc33d7a3fe9a134c6942b4bbd3b16b3247caa99301a3358299568ed"
TERMINAL = {"SUCCEEDED", "FAILED", "CANCELLED", "TIMED_OUT", "INTERRUPTED"}


def free_port():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return listener.getsockname()[1]


class ApiProcess:
    def __init__(self):
        self.port = free_port()
        self.base = f"http://127.0.0.1:{self.port}"
        LOG_DIR.mkdir(parents=True, exist_ok=True)
        self.log_path = LOG_DIR / f"{datetime.now():%Y%m%d-%H%M%S}-{uuid.uuid4().hex[:8]}.log"
        self.log = self.log_path.open("wb")
        java = Path(os.environ["JAVA_HOME"]) / "bin/java.exe" if os.name == "nt" else "java"
        self.process = subprocess.Popen([str(java), "-Duser.timezone=UTC", "-Xmx192m", "-jar", str(JAR),
                                         f"--server.port={self.port}"], cwd=ROOT, stdout=self.log, stderr=subprocess.STDOUT)

    def start(self):
        began = time.perf_counter()
        while time.perf_counter() - began < 60:
            if self.process.poll() is not None:
                raise RuntimeError(f"API exited during startup; see {self.log_path}")
            try:
                health = self.call("GET", "/v1/health")
                if health["status"] == "UP":
                    return (time.perf_counter() - began) * 1000
            except (URLError, TimeoutError, ConnectionError):
                pass
            time.sleep(0.1)
        raise TimeoutError(f"API startup timed out; see {self.log_path}")

    def call(self, method, path, payload=None, expected=200, key=None, token="primary"):
        headers = {"Accept": "application/json"}
        if token == "primary":
            token = os.environ["FQE_API_TOKEN"]
        if token is not None:
            headers["Authorization"] = "Bearer " + token
        if key is not None:
            headers["Idempotency-Key"] = key
        data = None
        if payload is not None:
            headers["Content-Type"] = "application/json"
            data = json.dumps(payload).encode("utf-8")
        request = Request(self.base + path, data=data, headers=headers, method=method)
        try:
            with urlopen(request, timeout=10) as response:
                status = response.status
                body = response.read()
        except HTTPError as response:
            status = response.code
            body = response.read()
        if status != expected:
            raise AssertionError(f"{method} {path}: expected HTTP {expected}, got {status}: {body[:300]!r}")
        return json.loads(body)

    def submit(self, sql, mode="OPTIMIZED", timeout=60, key=None, expected=202):
        return self.call("POST", "/v1/queries", {"sql": sql, "mode": mode, "timeoutSeconds": timeout}, expected, key)

    def status(self, query_id):
        return self.call("GET", f"/v1/queries/{query_id}")

    def wait_state(self, query_id, states=TERMINAL, timeout=70):
        end = time.perf_counter() + timeout
        while time.perf_counter() < end:
            job = self.status(query_id)
            if job["state"] in states:
                return job
            if job["state"] in TERMINAL:
                raise AssertionError(f"Expected {states}, got terminal {job['state']}")
            time.sleep(0.05)
        raise TimeoutError(f"Job {query_id} did not reach {states}")

    def stop(self, abrupt=False):
        # Only this harness-owned child is touched. POSIX terminate permits graceful shutdown.
        if self.process.poll() is None:
            if abrupt:
                self.process.kill()
            else:
                self.process.terminate()
            try:
                self.process.wait(15)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait(10)
        self.log.close()


def get_rows(api, query_id, limit=250):
    offset = 0
    rows = []
    pages = 0
    metadata = None
    while True:
        page = api.call("GET", f"/v1/queries/{query_id}/results?offset={offset}&limit={limit}")
        pages += 1
        if metadata is None:
            metadata = (page["rowCount"], page["payloadBytes"], page["sha256"], page["columns"])
        assert metadata == (page["rowCount"], page["payloadBytes"], page["sha256"], page["columns"])
        assert page["offset"] == offset and len(page["rows"]) <= limit
        rows.extend(page["rows"])
        if page["nextOffset"] is None:
            break
        assert page["nextOffset"] == offset + len(page["rows"]) and page["rows"]
        offset = page["nextOffset"]
    encoded = b"".join((json.dumps(row, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8") for row in rows)
    assert len(rows) == metadata[0] and len(encoded) == metadata[1]
    assert hashlib.sha256(encoded).hexdigest() == metadata[2]
    return rows, metadata, pages


def assert_historical(rows):
    assert len(rows) == 4162 and len({row[0] for row in rows}) == 3985
    fingerprint = hashlib.sha256("".join("|".join(row) + "\n" for row in rows).encode("ascii")).hexdigest()
    assert fingerprint == EVIDENCE_SHA, "Historical CSV oracle mismatch"


def basic_contract(api):
    assert any(table["name"] == "mongo.feedback.olist_reviews" for table in api.call("GET", "/v1/catalog"))
    assert api.submit("DELETE FROM pg.commerce.orders", expected=400)["code"] == "INVALID_REQUEST"
    assert api.submit(FIXTURE, timeout=0, expected=400)["code"] == "INVALID_REQUEST"
    assert api.call("GET", f"/v1/queries/{uuid.uuid4()}", expected=404)["code"] == "NOT_FOUND"
    key = f"api-test-{uuid.uuid4().hex}"
    first = api.submit(FIXTURE, key=key)
    replay = api.submit(FIXTURE, key=key, expected=200)
    assert first["queryId"] == replay["queryId"] and replay["replay"]
    assert api.submit("SELECT order_id FROM pg.commerce.orders", key=key, expected=409)["code"] == "IDEMPOTENCY_CONFLICT"
    query_id = first["queryId"]
    assert api.wait_state(query_id)["state"] == "SUCCEEDED"
    rows, metadata, pages = get_rows(api, query_id, limit=2)
    assert rows == EXPECTED_FIXTURE and pages == 2
    assert metadata[3][1]["type"] == "INT64" and metadata[3][2]["type"] == "DECIMAL"
    assert api.call("POST", f"/v1/queries/{query_id}/cancel")["state"] == "SUCCEEDED"
    assert api.call("GET", f"/v1/queries/{query_id}/results?limit=251", expected=400)["code"] == "INVALID_REQUEST"
    assert any(job["queryId"] == query_id for job in api.call("GET", "/v1/queries?limit=100"))
    print("Validated HTTP status codes, catalog, idempotency, exact numeric strings, pagination and terminal immutability", flush=True)


def measure(api, mode):
    began = time.perf_counter_ns()
    accepted = api.submit(HISTORICAL, mode=mode)
    submit_ms = (time.perf_counter_ns() - began) / 1e6
    query_id = accepted["queryId"]
    terminal = api.wait_state(query_id)
    completion_ms = (time.perf_counter_ns() - began) / 1e6
    assert terminal["state"] == "SUCCEEDED", terminal
    start_fetch = time.perf_counter_ns()
    rows, metadata, pages = get_rows(api, query_id)
    fetch_ms = (time.perf_counter_ns() - start_fetch) / 1e6
    assert_historical(rows)
    assert pages == 17
    plan = api.call("GET", f"/v1/queries/{query_id}/plan")
    assert plan["plan"]["partitioned"] and len(plan["plan"]["joins"]) == 2
    metrics = plan["metrics"]
    assert sum(metrics["fetchedRows"].values()) == (302551 if mode == "BASELINE" else 124987)
    assert metrics["intermediateRows"] == (103677 if mode == "BASELINE" else 4162)
    return {"query_id": query_id, "submit_ms": submit_ms, "completion_ms": completion_ms,
            "fetch_ms": fetch_ms, "engine_ms": metrics["engineTotalMillis"], "payload_bytes": metadata[1],
            "sha256": metadata[2]}


def benchmark(api):
    measured = {"BASELINE": [], "OPTIMIZED": []}
    for pair in range(4):
        order = ["BASELINE", "OPTIMIZED"] if pair % 2 == 0 else ["OPTIMIZED", "BASELINE"]
        samples = {mode: measure(api, mode) for mode in order}
        assert samples["BASELINE"]["sha256"] == samples["OPTIMIZED"]["sha256"]
        print(f"HTTP pair {pair + 1} {'warmup' if pair == 0 else 'measured'}: "
              + ", ".join(f"{mode} {samples[mode]['completion_ms']:.3f} ms" for mode in order), flush=True)
        if pair:
            for mode in order:
                measured[mode].append(samples[mode])
    for mode, samples in measured.items():
        print(mode + " HTTP benchmark (milliseconds):", flush=True)
        for field in ("submit_ms", "completion_ms", "fetch_ms", "engine_ms"):
            values = [sample[field] for sample in samples]
            print(f"  {field} samples={[round(value, 3) for value in values]} median={statistics.median(values):.3f}", flush=True)
        print(f"  payload_bytes={samples[-1]['payload_bytes']} checksum={samples[-1]['sha256']}", flush=True)
    return measured["OPTIMIZED"][-1]["query_id"]


def saturated_queue(api):
    active = [api.submit(HISTORICAL, mode="BASELINE")["queryId"] for _ in range(2)]
    for query_id in active:
        assert api.wait_state(query_id, {"RUNNING"}, timeout=3)["state"] == "RUNNING"
    queued = [api.submit(HISTORICAL, mode="BASELINE")["queryId"] for _ in range(4)]
    capacity = api.call("GET", "/v1/health")["capacity"]
    assert capacity["active"] == 2 and capacity["queued"] == 4, capacity
    rejected = api.submit(HISTORICAL, expected=429)
    assert rejected["code"] == "QUEUE_FULL"
    assert api.call("POST", f"/v1/queries/{queued[-1]}/cancel")["state"] == "CANCELLED"
    deadline = api.submit(HISTORICAL, timeout=1)["queryId"]
    timed = api.wait_state(deadline)
    assert timed["state"] == "TIMED_OUT" and timed["startedAt"] is None, timed
    for query_id in active + queued[:-1]:
        api.call("POST", f"/v1/queries/{query_id}/cancel")
    for query_id in active + queued[:-1]:
        api.wait_state(query_id)

    # Test running cancellation separately so the one-second queue deadline cannot
    # consume the execution window on a fast machine.
    cancel_id = api.submit(HISTORICAL, mode="BASELINE")["queryId"]
    api.wait_state(cancel_id, {"RUNNING"}, timeout=3)
    cancellation_started = time.perf_counter_ns()
    requested = api.call("POST", f"/v1/queries/{cancel_id}/cancel")
    assert requested["state"] in {"CANCELLING", "CANCELLED"}, requested
    assert api.wait_state(cancel_id)["state"] == "CANCELLED"
    cancellation_ms = (time.perf_counter_ns() - cancellation_started) / 1e6
    assert api.call("GET", f"/v1/queries/{cancel_id}/results", expected=409)["code"] == "RESULT_NOT_READY"
    recovered = api.submit(FIXTURE)["queryId"]
    assert api.wait_state(recovered)["state"] == "SUCCEEDED"
    print(f"Overload: 2 running + 4 queued, excess HTTP 429; queued cancellation and timeout passed; running cancellation observed in {cancellation_ms:.3f} ms", flush=True)


def main():
    if not JAR.is_file():
        raise FileNotFoundError(f"Build the executable Spring Boot JAR first: {JAR}")
    api = ApiProcess()
    try:
        print(f"Spring Boot startup: {api.start():.3f} ms", flush=True)
        basic_contract(api)
        durable_id = benchmark(api)
        saturated_queue(api)

        running = [api.submit(HISTORICAL, mode="BASELINE")["queryId"] for _ in range(2)]
        for query_id in running:
            api.wait_state(query_id, {"RUNNING"}, timeout=3)
        queued = api.submit(HISTORICAL, mode="BASELINE")["queryId"]
        assert api.status(queued)["state"] == "QUEUED"
        api.stop(abrupt=True)

        api = ApiProcess()
        print(f"Restart startup: {api.start():.3f} ms", flush=True)
        for query_id in running + [queued]:
            assert api.status(query_id)["state"] == "INTERRUPTED"
            api.call("GET", f"/v1/queries/{query_id}/results", expected=409)
        assert api.status(durable_id)["state"] == "SUCCEEDED"
        rows, _, _ = get_rows(api, durable_id)
        assert_historical(rows)
        print("Abrupt process restart: recovered 2 running + 1 queued job as INTERRUPTED; completed 4,162-row result survived with exact digest", flush=True)
    finally:
        api.stop()


if __name__ == "__main__":
    main()
