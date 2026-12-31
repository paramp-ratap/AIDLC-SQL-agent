"""Exercise a source outage and crash recovery against isolated local metadata."""
# Learning walkthrough: Injects faults through a test-owned Mongo TCP proxy and an isolated metadata database. It validates failure, cancellation and abrupt child-process restart.
import json
import os
import secrets
import select
import socket
import socketserver
from threading import Event, Thread
import time
from urllib.parse import quote
import uuid

from verify_release import ARTIFACTS, EVIDENCE, EXPECTED_SUMMARY, ROOT, SUMMARY, docker, operations_fixture, read_env
from verify_api import ApiProcess, get_rows


class MongoProxy(socketserver.ThreadingTCPServer):
    """A loopback TCP forwarder whose fault affects only the test application."""
    daemon_threads = True

    def __init__(self):
        self.available = Event()
        self.available.set()
        self.forwarding = Event()
        self.forwarding.set()
        super().__init__(("127.0.0.1", 0), ForwardConnection)


class ForwardConnection(socketserver.BaseRequestHandler):
    def handle(self):
        if not self.server.available.is_set():
            return
        try:
            with socket.create_connection(("127.0.0.1", 17017), timeout=2) as upstream:
                while self.server.available.is_set():
                    if not self.server.forwarding.wait(timeout=.1):
                        continue
                    readable, _, _ = select.select([self.request, upstream], [], [], .1)
                    for source in readable:
                        data = source.recv(65536)
                        if not data:
                            return
                        (upstream if source == self.request else self.request).sendall(data)
        except OSError:
            return


def run(api, sql, oracle):
    began = time.perf_counter()
    job_id = api.submit(sql)["queryId"]
    job = api.wait_state(job_id)
    assert job["state"] == "SUCCEEDED", job["errorCode"]
    rows, metadata, _ = get_rows(api, job_id)
    assert rows == oracle
    return job_id, {"rows": len(rows), "sha256": metadata[2],
                    "wallMillis": round((time.perf_counter() - began) * 1000)}


def main():
    database = "fqe_recovery_" + uuid.uuid4().hex[:10]
    values = read_env(ROOT / "infra/.env")
    proxy = MongoProxy()
    listener = Thread(target=proxy.serve_forever, daemon=True)
    listener.start()
    settings = {key: values[key] for key in ("FQE_METADATA_PASSWORD", "FQE_POSTGRES_READER_PASSWORD",
                                             "FQE_MYSQL_READER_PASSWORD", "FQE_MONGO_READER_PASSWORD")}
    settings.update(FQE_API_TOKEN=secrets.token_hex(32), FQE_REVIEWER_TOKEN=secrets.token_hex(32),
                    FQE_CATALOG_FILE=str(ROOT / "infra/cloud/catalog.json"), FQE_MODEL_PROVIDER="disabled",
                    FQE_METADATA_JDBC_URL=f"jdbc:postgresql://127.0.0.1:15432/{database}?sslmode=disable",
                    FQE_METADATA_USERNAME="fqe_job_writer", FQE_POSTGRES_USERNAME="fqe_reader",
                    FQE_POSTGRES_JDBC_URL="jdbc:postgresql://127.0.0.1:15432/fqe_demo?sslmode=disable",
                    FQE_MYSQL_USERNAME="fqe_reader", FQE_MYSQL_JDBC_URL="jdbc:mysql://127.0.0.1:13306/operations?sslMode=REQUIRED",
                    FQE_MONGO_URI=f"mongodb://fqe_reader:{quote(settings['FQE_MONGO_READER_PASSWORD'], safe='')}@127.0.0.1:{proxy.server_address[1]}/operations?authSource=operations",
                    FQE_ACTIVE_LIMIT="1", FQE_QUEUED_LIMIT="4", FQE_DAILY_QUERY_LIMIT="0",
                    FQE_RETENTION_HOURS="0", FQE_METADATA_POOL_SIZE="4")
    previous = {key: os.environ.get(key) for key in settings}
    api = None
    created = False
    try:
        docker("exec", "fqe-local-orders-1", "psql", "-U", "fqe_admin", "-d", "postgres",
               "-v", "ON_ERROR_STOP=1", "-c", f"CREATE DATABASE {database} OWNER fqe_job_writer")
        created = True
        os.environ.update(settings)
        api = ApiProcess()
        report = {"initialStartupMillis": round(api.start())}
        oracle = operations_fixture()[3]
        durable_id, report["beforeFailure"] = run(api, EVIDENCE, oracle)
        proxy.available.clear()
        began = time.perf_counter()
        failed_id = api.submit(EVIDENCE)["queryId"]
        job = api.wait_state(failed_id)
        assert job["state"] == "FAILED" and job["errorCode"] == "SOURCE_FAILURE", job
        assert api.call("GET", f"/v1/queries/{failed_id}/results", expected=409)["code"] == "RESULT_NOT_READY"
        assert api.call("GET", "/v1/health")["status"] == "UP"
        report["sourceFailure"] = {"state": job["state"], "errorCode": job["errorCode"],
                                   "wallMillis": round((time.perf_counter() - began) * 1000)}
        proxy.available.set()
        _, report["afterRestore"] = run(api, SUMMARY, EXPECTED_SUMMARY)
        print(f"Source fault: {report['sourceFailure']}; restored query: {report['afterRestore']['wallMillis']} ms", flush=True)

        proxy.forwarding.clear()
        cancelled = api.submit(EVIDENCE, mode="BASELINE")["queryId"]
        assert api.wait_state(cancelled, {"RUNNING"}, timeout=5)["state"] == "RUNNING"
        began = time.perf_counter()
        cancellation = api.call("POST", f"/v1/queries/{cancelled}/cancel")
        assert cancellation["state"] in {"CANCELLING", "CANCELLED"}
        job = api.wait_state(cancelled)
        assert job["state"] == "CANCELLED", job
        assert api.call("GET", f"/v1/queries/{cancelled}/results", expected=409)["code"] == "RESULT_NOT_READY"
        report["runningCancellation"] = {"state": job["state"], "wallMillis": round((time.perf_counter() - began) * 1000)}
        proxy.forwarding.set()
        _, report["afterCancellation"] = run(api, SUMMARY, EXPECTED_SUMMARY)

        proxy.forwarding.clear()
        running = api.submit(EVIDENCE, mode="BASELINE")["queryId"]
        assert api.wait_state(running, {"RUNNING"}, timeout=5)["state"] == "RUNNING"
        queued = api.submit(SUMMARY)["queryId"]
        assert api.status(queued)["state"] == "QUEUED"
        api.stop(abrupt=True)
        api = None
        proxy.forwarding.set()
        api = ApiProcess()
        report["restartStartupMillis"] = round(api.start())
        for job_id in (running, queued):
            assert api.status(job_id)["state"] == "INTERRUPTED"
            assert api.call("GET", f"/v1/queries/{job_id}/results", expected=409)["code"] == "RESULT_NOT_READY"
        rows, metadata, _ = get_rows(api, durable_id)
        assert rows == oracle and metadata[2] == report["beforeFailure"]["sha256"]
        _, report["afterRestart"] = run(api, SUMMARY, EXPECTED_SUMMARY)
        report["recoveredInterruptedJobs"] = 2
        report["completedResultSurvived"] = True
        ARTIFACTS.mkdir(parents=True, exist_ok=True)
        (ARTIFACTS / "local-recovery.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
        print(json.dumps(report), flush=True)
    finally:
        if api is not None:
            api.stop()
        proxy.available.clear()
        proxy.forwarding.set()
        proxy.shutdown()
        proxy.server_close()
        listener.join(timeout=5)
        for key, value in previous.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value
        if created:
            docker("exec", "fqe-local-orders-1", "psql", "-U", "fqe_admin", "-d", "postgres",
                   "-v", "ON_ERROR_STOP=1", "-c", f"DROP DATABASE {database}")


if __name__ == "__main__":
    main()
