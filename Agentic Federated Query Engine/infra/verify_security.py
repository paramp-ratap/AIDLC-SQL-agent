"""Black-box authorization, migration behavior, and HTTP timing for the authenticated API."""
# Learning walkthrough: Black-box security checks exercise authentication, two identities and owner-scoped routes through HTTP.
import http.client
import json
import os
import statistics
import time
from urllib.request import Request, urlopen
import uuid

from verify_api import ApiProcess, FIXTURE, HISTORICAL, EXPECTED_FIXTURE, get_rows


def measure(api, path, token, expected):
    for _ in range(20):
        api.call("GET", path, token=token, expected=expected)
    values = []
    for _ in range(100):
        start = time.perf_counter_ns()
        api.call("GET", path, token=token, expected=expected)
        values.append((time.perf_counter_ns() - start) / 1e6)
    return round(statistics.median(values), 3), round(sorted(values)[94], 3)


def verify(api):
    reviewer = os.environ["FQE_REVIEWER_TOKEN"]
    assert api.call("GET", "/v1/healthz", token=None) == {"status": "UP"}
    for method, path, body in [("GET", "/v1/catalog", None), ("GET", "/v1/health", None),
                               ("GET", "/v1/queries", None), ("POST", "/v1/queries", {"sql": FIXTURE}),
                               ("POST", "/v1/agent/plan", {"question": "Show orders"})]:
        assert api.call(method, path, body, expected=401, token=None)["code"] == "UNAUTHORIZED"
    assert api.call("GET", "/v1/me", expected=401, token="0" * 64)["code"] == "UNAUTHORIZED"
    assert api.call("GET", "/v1/me")["user"] == "jainam"
    assert api.call("GET", "/v1/me", token=reviewer)["user"] == "reviewer"
    assert api.call("POST", "/v1/agent/plan", {"question": " "}, expected=400, token=reviewer)["code"] == "INVALID_REQUEST"
    assert api.call("POST", "/v1/queries", {"sql": "a" * 65536}, expected=413)["code"] == "PAYLOAD_TOO_LARGE"
    connection = http.client.HTTPConnection("127.0.0.1", api.port, timeout=10)
    try:
        connection.request("POST", "/v1/queries", body=iter([b'{"sql":"SELECT order_id FROM pg.commerce.orders"}']),
                           headers={"Authorization": "Bearer " + os.environ["FQE_API_TOKEN"], "Content-Type": "application/json"}, encode_chunked=True)
        invalid = connection.getresponse()
        assert invalid.status == 411, invalid.status
        assert json.loads(invalid.read())["code"] == "LENGTH_REQUIRED"
    finally:
        connection.close()
    with urlopen(Request(api.base + "/v1/catalog", headers={"Authorization": "Bearer " + reviewer}), timeout=10) as response:
        assert "no-store" in response.headers.get("Cache-Control", "")
        assert response.headers.get("X-Content-Type-Options") == "nosniff"
        assert not response.headers.get("Set-Cookie")
    key = "security-" + uuid.uuid4().hex
    first = api.submit(FIXTURE, key=key)["queryId"]
    other = api.call("POST", "/v1/queries", {"sql": FIXTURE}, 202, key, reviewer)["queryId"]
    assert first != other
    for route, method in [("", "GET"), ("/plan", "GET"), ("/results", "GET"), ("/cancel", "POST")]:
        assert api.call(method, f"/v1/queries/{first}{route}", expected=404, token=reviewer)["code"] == "NOT_FOUND"
        assert api.call(method, f"/v1/queries/{other}{route}", expected=404)["code"] == "NOT_FOUND"
        assert api.call(method, f"/v1/queries/{first}{route}", expected=401, token=None)["code"] == "UNAUTHORIZED"
    assert first in {job["queryId"] for job in api.call("GET", "/v1/queries?limit=100")}
    assert first not in {job["queryId"] for job in api.call("GET", "/v1/queries?limit=100", token=reviewer)}
    assert other not in {job["queryId"] for job in api.call("GET", "/v1/queries?limit=100")}
    assert api.submit(FIXTURE, key=key, expected=200)["queryId"] == first
    assert api.call("POST", "/v1/queries", {"sql": FIXTURE}, 200, key, reviewer)["queryId"] == other
    assert api.wait_state(first)["state"] == "SUCCEEDED"
    assert get_rows(api, first)[0] == EXPECTED_FIXTURE
    for _ in range(100):
        job = api.call("GET", f"/v1/queries/{other}", token=reviewer)
        if job["state"] == "SUCCEEDED":
            break
        time.sleep(0.05)
    else:
        raise AssertionError("Reviewer job did not complete")
    assert api.call("GET", f"/v1/queries/{other}/results", token=reviewer)["rows"] == EXPECTED_FIXTURE
    # Exercise the cancellation path during real historical execution, rather than only terminal state.
    running = api.submit(HISTORICAL, mode="BASELINE")["queryId"]
    api.wait_state(running, {"RUNNING"}, timeout=3)
    assert api.call("POST", f"/v1/queries/{running}/cancel", expected=404, token=reviewer)["code"] == "NOT_FOUND"
    assert api.call("POST", f"/v1/queries/{running}/cancel")["state"] in {"CANCELLING", "CANCELLED"}
    assert api.wait_state(running)["state"] == "CANCELLED"
    print("Security: authenticated identity, anonymous 401, cross-owner 404 for all job routes, scoped replay, 411/413, no-store headers and active cancellation passed", flush=True)
    return first, other


def main():
    api = ApiProcess()
    try:
        api.start()
        assert "Using generated security password" not in api.log_path.read_text(encoding="utf-8", errors="replace")
        first, other = verify(api)
        print("HTTP 100 samples, 20 warmups (median ms, p95 ms):", flush=True)
        print("authenticated catalog", measure(api, "/v1/catalog", "primary", 200), flush=True)
        print("unauthenticated catalog rejection", measure(api, "/v1/catalog", None, 401), flush=True)
        print("owner job status", measure(api, f"/v1/queries/{first}", "primary", 200), flush=True)
        print("other-owner job status rejection", measure(api, f"/v1/queries/{first}", os.environ["FQE_REVIEWER_TOKEN"], 404), flush=True)
        api.stop()
        api = ApiProcess()
        api.start()
        assert api.status(first)["state"] == "SUCCEEDED"
        assert api.call("GET", f"/v1/queries/{first}", token=os.environ["FQE_REVIEWER_TOKEN"], expected=404)["code"] == "NOT_FOUND"
        assert api.call("GET", f"/v1/queries/{other}/results", token=os.environ["FQE_REVIEWER_TOKEN"])["rows"] == EXPECTED_FIXTURE
        print("Restart: durable owner isolation and reviewer result preserved", flush=True)
    finally:
        api.stop()


if __name__ == "__main__":
    main()
