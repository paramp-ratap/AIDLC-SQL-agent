"""Independently calculate aggregate answers and benchmark the authenticated real database API."""
# Learning walkthrough: Checks SQL aggregation through the API against independently computed expected results and measured execution behavior.
import hashlib
import json
from collections import defaultdict
from decimal import Decimal, ROUND_HALF_EVEN
from pathlib import Path
import statistics
import time
from zipfile import ZipFile

from olist.load_olist import ARCHIVE, ARCHIVE_SHA256, read_orders, read_payments, read_reviews
from verify_api import ApiProcess, get_rows, HISTORICAL, assert_historical

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "benchmarks/runs/aggregation"
OPERATIONS = ROOT / "datasets/generated/catalog/operations-expected.json"
OLIST = """SELECT r.rating, COUNT(*) AS evidence_count, SUM(p.amount) AS total_amount,
AVG(p.amount) AS avg_amount, MIN(p.amount) AS min_amount, MAX(p.amount) AS max_amount
FROM pg.commerce.olist_orders o JOIN mysql.billing.olist_payments p ON o.order_id=p.order_id
JOIN mongo.feedback.olist_reviews r ON o.order_id=r.order_id
WHERE o.status='delivered' AND o.delivered_date>o.estimated_delivery_date AND p.amount>0 AND r.rating<=2
GROUP BY r.rating HAVING COUNT(*)>100 ORDER BY r.rating"""
OPS = """SELECT a.region,COUNT(*) AS evidence_count,SUM(e.cost) AS total_cost,
AVG(e.cost) AS mean_cost,MIN(e.cost) AS min_cost,MAX(e.cost) AS max_cost
FROM ops_pg.operations.assets a JOIN ops_mysql.operations.service_events e ON a.asset_id=e.asset_id
JOIN ops_mongo.operations.asset_signals s ON a.asset_id=s.asset_id
WHERE a.criticality>=3 AND e.duration_minutes>60 AND s.temperature_c>=75 AND s.active=TRUE
GROUP BY a.region HAVING COUNT(*)>=20 ORDER BY evidence_count DESC,a.region"""
GLOBAL = "SELECT COUNT(*) AS orders,COUNT(delivered_date) AS delivered,MIN(delivered_date) AS earliest,MAX(delivered_date) AS latest FROM pg.commerce.olist_orders"


def summarize(groups, threshold, descending=False):
    result = []
    for key, amounts in groups.items():
        if len(amounts) < threshold:
            continue
        total = sum(amounts, Decimal(0))
        average = (total / len(amounts)).quantize(Decimal("0.000001"), rounding=ROUND_HALF_EVEN)
        result.append([str(key), str(len(amounts)), f"{total:.2f}", f"{average:.6f}", f"{min(amounts):.2f}", f"{max(amounts):.2f}"])
    return sorted(result, key=(lambda row: (-int(row[1]), row[0])) if descending else (lambda row: row[0]))


def independent_oracles():
    with ARCHIVE.open("rb") as file:
        assert hashlib.file_digest(file, "sha256").hexdigest() == ARCHIVE_SHA256
    with ZipFile(ARCHIVE) as archive:
        orders = read_orders(archive)
        payments = read_payments(archive, orders)
        reviews = read_reviews(archive, orders)
    late_orders = {key for key, (status, delivered, estimated) in orders.items()
                   if status == "delivered" and delivered is not None and delivered > estimated}
    payments_by_order = defaultdict(list)
    for (key, _), amount in payments.items():
        if key in late_orders and amount > 0:
            payments_by_order[key].append(amount)
    grouped = defaultdict(list)
    for review in reviews:
        if review["rating"] <= 2:
            grouped[review["rating"]].extend(payments_by_order.get(review["order_id"], []))
    assert sum(map(len, grouped.values())) == 4162
    operations = defaultdict(list)
    for row in json.loads(OPERATIONS.read_text(encoding="utf-8")):
        operations[row[1]].append(Decimal(row[3]))
    assert sum(map(len, operations.values())) == 139
    delivery_dates = [delivered for _, delivered, _ in orders.values() if delivered is not None]
    expected = {"olist": summarize(grouped, 101), "operations": summarize(operations, 20, True),
                "global": [[str(len(orders)), str(len(delivery_dates)), str(min(delivery_dates)), str(max(delivery_dates))]]}
    print("Independent aggregate oracles:", json.dumps(expected), flush=True)
    return expected


def measure(api, sql, mode, expected):
    start = time.perf_counter_ns()
    identifier = api.submit(sql, mode=mode)["queryId"]
    terminal = api.wait_state(identifier)
    completion = (time.perf_counter_ns() - start) / 1e6
    assert terminal["state"] == "SUCCEEDED", terminal
    rows, result_metadata, _ = get_rows(api, identifier)
    if expected is None:
        assert_historical(rows)
    else:
        assert rows == expected, (mode, rows, expected)
    plan = api.call("GET", f"/v1/queries/{identifier}/plan")
    metrics = plan["metrics"]
    return {"observed_ms": round(completion, 3), "engine_ms": metrics["engineTotalMillis"],
            "rows": len(rows), "source_rows": sum(metrics["fetchedRows"].values()),
            "source_cells": sum(metrics["fetchedCells"].values()), "payload_bytes": result_metadata[1],
            "peak_retained_bytes": metrics["partitions"]["peakRetainedAccountedBytes"] if metrics["partitions"] else None,
            "aggregation": metrics["aggregation"], "groups_explain": plan["plan"]["groupBy"],
            "aggregates_explain": plan["plan"]["aggregates"]}


def pairs(api, name, sql, expected):
    samples = {"BASELINE": [], "OPTIMIZED": []}
    for pair in range(4):
        order = ["BASELINE", "OPTIMIZED"] if pair % 2 == 0 else ["OPTIMIZED", "BASELINE"]
        for mode in order:
            sample = measure(api, sql, mode, expected)
            assert sample["aggregation"] is not None and sample["aggregates_explain"]
            print(f"{name} {'warmup' if pair == 0 else 'pair '+str(pair)} {mode}: {json.dumps(sample)}", flush=True)
            if pair:
                samples[mode].append(sample)
    for mode, values in samples.items():
        print(f"{name} {mode} median observed={statistics.median(value['observed_ms'] for value in values):.3f} ms", flush=True)
    return samples


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    expected = independent_oracles()
    api = ApiProcess()
    try:
        api.start()
        results = {"olist": pairs(api, "olist", OLIST, expected["olist"]),
                   "operations": pairs(api, "operations", OPS, expected["operations"])}
        global_result = measure(api, GLOBAL, "OPTIMIZED", expected["global"])
        assert global_result["aggregation"]["inputRows"] == 99441 and global_result["rows"] == 1
        evidence = measure(api, HISTORICAL, "OPTIMIZED", None)
        assert evidence["rows"] == 4162 and evidence["aggregation"] is None
        print("Global nullable count:", json.dumps(global_result), flush=True)
        print("Raw evidence comparison:", json.dumps(evidence), flush=True)
        results["global"] = global_result
        results["evidence"] = evidence
        # An invalid query must fail on admission; too many valid groups must fail during execution.
        assert api.submit("SELECT status,COUNT(*) FROM pg.commerce.olist_orders", expected=400)["code"] == "INVALID_REQUEST"
        limit_id = api.submit("SELECT order_id,COUNT(*) FROM pg.commerce.olist_orders GROUP BY order_id")["queryId"]
        failure = api.wait_state(limit_id)
        assert failure["state"] == "FAILED" and failure["errorCode"] == "RESOURCE_LIMIT", failure
        assert api.call("GET", f"/v1/queries/{limit_id}/results", expected=409)["code"] == "RESULT_NOT_READY"
        print("Group limit correctly rejects 99,441 distinct groups without partial results", flush=True)
        (OUT / "latest.json").write_text(json.dumps({"expected": expected, "results": results}, indent=2), encoding="utf-8")
    finally:
        api.stop()


if __name__ == "__main__":
    main()
