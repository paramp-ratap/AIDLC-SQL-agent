"""Bounded, repeatable HTTP reliability evaluation for the free cloud release."""
# Learning walkthrough: A bounded hosted HTTP workload measures repeated latency, concurrency, idempotency, deadlines and wake behavior using retained query results.
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
import hashlib
import json
import statistics
from threading import Barrier
import time
import uuid

from verify_release import (ARTIFACTS, EVIDENCE, EXPECTED_SUMMARY, ROOT, SUMMARY,
                            operations_fixture, read_env, request, wait_health)

TERMINAL = {"SUCCEEDED", "FAILED", "CANCELLED", "TIMED_OUT", "INTERRUPTED"}


def ms(start):
    return round((time.perf_counter() - start) * 1000)


def fingerprint(rows):
    encoded = b"".join((json.dumps(row, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8") for row in rows)
    return hashlib.sha256(encoded).hexdigest()


def durable_wait(job):
    created = datetime.fromisoformat(job["createdAt"].replace("Z", "+00:00"))
    started = datetime.fromisoformat(job["startedAt"].replace("Z", "+00:00"))
    assert started >= created
    return round((started - created).total_seconds() * 1000)


def submit(base, token, sql, mode="OPTIMIZED", timeout=60, key=None):
    start = time.perf_counter()
    status, body = request(base, "POST", "/v1/queries", token,
                           {"sql": sql, "mode": mode, "timeoutSeconds": timeout},
                           key=key, expected=(200, 202, 429), return_status=True)
    return {"http": status, "body": body, "submitMillis": ms(start)}


def complete(base, token, query_id, oracle, began):
    deadline = time.perf_counter() + 75
    while time.perf_counter() < deadline:
        job = request(base, "GET", f"/v1/queries/{query_id}", token)
        if job["state"] in TERMINAL:
            break
        time.sleep(.5)
    else:
        raise TimeoutError(f"Job {query_id} did not reach a terminal state")
    terminal_ms = ms(began)
    assert job["state"] == "SUCCEEDED", f"Job {query_id} ended as {job['state']}"
    page = request(base, "GET", f"/v1/queries/{query_id}/results?limit=250", token)
    assert page["rows"] == oracle and page["nextOffset"] is None
    assert page["sha256"] == fingerprint(oracle)
    metrics = request(base, "GET", f"/v1/queries/{query_id}/plan", token)["metrics"]
    return {"queryId": query_id, "rows": len(oracle), "sha256": page["sha256"], "terminalMillis": terminal_ms,
            "wallMillis": ms(began), "engineMillis": metrics["engineExecutionMillis"],
            "queueMillis": metrics["engineQueueMillis"], "durableQueueMillis": durable_wait(job)}


def evaluate(base, tokens):
    primary, reviewer = tokens
    report = {"url": base, "startedAt": datetime.now(timezone.utc).isoformat(),
              "healthReadyMillis": wait_health(base)}
    capacity = request(base, "GET", "/v1/health", primary)["capacity"]
    assert capacity["activeLimit"] == 1 and capacity["queuedLimit"] == 4
    assert capacity["active"] == capacity["queued"] == 0, "Other work is active; run later"
    cutoff = datetime.now(timezone.utc) - timedelta(hours=24)
    for token, budget in ((primary, 13), (reviewer, 3)):
        jobs = request(base, "GET", "/v1/queries?limit=100", token)
        used = sum(datetime.fromisoformat(job["createdAt"].replace("Z", "+00:00")) >= cutoff for job in jobs)
        assert used + budget <= 25, "Insufficient daily demo quota for the planned bounded workload"

    oracle = operations_fixture()[3]
    pairs = []
    for index in range(4):
        pair = {}
        order = ("BASELINE", "OPTIMIZED") if index % 2 == 0 else ("OPTIMIZED", "BASELINE")
        for mode in order:
            began = time.perf_counter()
            accepted = submit(base, primary, EVIDENCE, mode)
            assert accepted["http"] == 202
            pair[mode] = complete(base, primary, accepted["body"]["queryId"], oracle, began)
        assert pair["BASELINE"]["sha256"] == pair["OPTIMIZED"]["sha256"]
        pairs.append(pair)
        print(f"Pair {index + 1} ({'warmup' if index == 0 else 'measured'}): "
              + ", ".join(f"{mode} {pair[mode]['wallMillis']} ms" for mode in order), flush=True)
    report["pairs"] = pairs
    report["medianWallMillis"] = {mode: statistics.median(pair[mode]["wallMillis"] for pair in pairs[1:])
                                  for mode in ("BASELINE", "OPTIMIZED")}

    # Independent clients begin admission together. No automatic retries of new work.
    barrier = Barrier(6)

    def burst(index):
        token = tokens[index % 2]
        barrier.wait(timeout=10)
        began = time.perf_counter()
        result = submit(base, token, EVIDENCE, "BASELINE", key=uuid.uuid4().hex)
        if result["http"] == 429:
            assert result["body"]["code"] == "QUEUE_FULL"
            return {"http": 429, "submitMillis": result["submitMillis"], "owner": index % 2}
        assert result["http"] == 202
        job_id = result["body"]["queryId"]
        assert request(base, "GET", f"/v1/queries/{job_id}", tokens[1 - index % 2], expected=404)["code"] == "NOT_FOUND"
        return {"http": 202, "submitMillis": result["submitMillis"], "owner": index % 2,
                **complete(base, token, job_id, oracle, began)}

    with ThreadPoolExecutor(max_workers=6) as workers:
        report["burst"] = list(workers.map(burst, range(6)))
    count = sum(sample["http"] == 202 for sample in report["burst"])
    assert 1 <= count <= 6
    assert request(base, "GET", "/v1/health", primary)["capacity"]["active"] == 0
    print(f"Six simultaneous clients: {count} exact completions, {6 - count} HTTP 429", flush=True)

    key = uuid.uuid4().hex
    barrier = Barrier(3)

    def replay(_):
        barrier.wait(timeout=10)
        return submit(base, primary, SUMMARY, key=key)

    began = time.perf_counter()
    with ThreadPoolExecutor(max_workers=3) as workers:
        attempts = list(workers.map(replay, range(3)))
    assert sorted(attempt["http"] for attempt in attempts) == [200, 200, 202]
    ids = {attempt["body"]["queryId"] for attempt in attempts}
    assert len(ids) == 1 and sum(attempt["body"]["replay"] for attempt in attempts) == 2
    job_id = ids.pop()
    report["idempotency"] = {"httpStatuses": [attempt["http"] for attempt in attempts],
                             **complete(base, primary, job_id, EXPECTED_SUMMARY, began)}
    conflict = request(base, "POST", "/v1/queries", primary,
                       {"sql": EVIDENCE, "mode": "OPTIMIZED", "timeoutSeconds": 60},
                       key=key, expected=409)
    assert conflict["code"] == "IDEMPOTENCY_CONFLICT"
    assert request(base, "POST", f"/v1/queries/{job_id}/cancel", primary)["state"] == "SUCCEEDED"

    # The 1-second deadline can win before or during execution. A fast success is also legal.
    began = time.perf_counter()
    accepted = submit(base, primary, EVIDENCE, "BASELINE", timeout=1)
    assert accepted["http"] == 202
    deadline_id = accepted["body"]["queryId"]
    until = time.perf_counter() + 20
    while time.perf_counter() < until:
        job = request(base, "GET", f"/v1/queries/{deadline_id}", primary)
        if job["state"] in TERMINAL:
            break
        time.sleep(.5)
    else:
        raise TimeoutError("One-second deadline did not reach a terminal state")
    assert job["state"] in {"TIMED_OUT", "SUCCEEDED"}, job["state"]
    if job["state"] == "TIMED_OUT":
        assert request(base, "GET", f"/v1/queries/{deadline_id}/results", primary,
                       expected=409)["code"] == "RESULT_NOT_READY"
    else:
        complete(base, primary, deadline_id, oracle, began)
    report["deadline"] = {"state": job["state"], "wallMillis": ms(began), "started": job["startedAt"] is not None}
    assert request(base, "GET", "/v1/health", primary)["capacity"]["active"] == 0
    print(f"Idempotency: one admission and two replays; deadline: {job['state']}", flush=True)
    return report


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--url", required=True, help="Authorized deployed HTTPS URL")
    parser.add_argument("--observe-wake", action="store_true", help="After natural idle, observe readiness and a retained result without submitting new queries")
    args = parser.parse_args()
    if not args.url.startswith("https://"):
        raise ValueError("Hosted release must use HTTPS")
    values = read_env(ROOT / "infra/cloud/.env.runtime")
    base = args.url.rstrip("/")
    ARTIFACTS.mkdir(parents=True, exist_ok=True)
    if args.observe_wake:
        token = values["FQE_API_TOKEN"]
        began = datetime.now(timezone.utc)
        ready = wait_health(base)
        jobs = request(base, "GET", "/v1/queries?limit=100", token)
        previous = next((job for job in jobs if job["state"] == "SUCCEEDED" and job["sql"] == EVIDENCE), None)
        assert previous, "Run the evidence benchmark first so its retained result can be checked"
        job_id = previous["queryId"]
        page = request(base, "GET", f"/v1/queries/{job_id}/results?limit=250", token)
        oracle = operations_fixture()[3]
        assert page["rows"] == oracle and page["nextOffset"] is None
        assert page["sha256"] == fingerprint(oracle)
        health = request(base, "GET", "/v1/health", token)
        assert health["status"] == "UP"
        report = {"startedAt": began.isoformat(), "healthReadyMillis": ready,
                  "retainedResultCreatedAt": previous["createdAt"], "retainedRows": page["rowCount"],
                  "sha256": page["sha256"], "retainedDurableQueueMillis": durable_wait(previous)}
        (ARTIFACTS / "hosted-idle-wake.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
        print(json.dumps(report), flush=True)
        return
    report = evaluate(base, (values["FQE_API_TOKEN"], values["FQE_REVIEWER_TOKEN"]))
    (ARTIFACTS / "hosted-reliability.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
    print(json.dumps({"medianWallMillis": report["medianWallMillis"], "deadline": report["deadline"]}), flush=True)


if __name__ == "__main__":
    main()
