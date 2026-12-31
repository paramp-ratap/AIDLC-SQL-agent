"""Measure real discovered-schema queries and prove new source names/tables work without recompilation."""
# Learning walkthrough: Verifies dynamically discovered relations and cross-source outcomes through the normal backend API.
import json
import os
from pathlib import Path
import re
import statistics
import subprocess
import time
import uuid

from verify_api import ApiProcess, get_rows

ROOT = Path(__file__).resolve().parents[1]
DATA = ROOT / "datasets/generated/catalog"
ARTIFACTS = ROOT / "benchmarks/runs/catalog"
ITEMS = """SELECT o.order_id,i.item_seq,i.product_id,i.price,i.freight_value
FROM pg.commerce.olist_orders o JOIN mysql.billing.olist_items i ON o.order_id=i.order_id
WHERE o.status='delivered' AND o.delivered_date>o.estimated_delivery_date AND i.price>100 AND i.freight_value>10
ORDER BY o.order_id,i.item_seq"""
OPS = """SELECT a.asset_id,a.region,e.event_id,e.cost,s.temperature_c,s.active
FROM ops_pg.operations.assets a JOIN ops_mysql.operations.service_events e ON a.asset_id=e.asset_id
JOIN ops_mongo.operations.asset_signals s ON a.asset_id=s.asset_id
WHERE a.criticality>=3 AND e.duration_minutes>60 AND s.temperature_c>=75 AND s.active=TRUE
ORDER BY a.asset_id,e.event_id"""


def discovery_time(api):
    log = api.log_path.read_text(encoding="utf-8", errors="replace")
    match = re.search(r"Discovered (\d+) relations in (\d+) ms", log)
    assert match, "Discovery measurement missing"
    return tuple(map(int, match.groups()))


def run_query(api, sql, mode, expected):
    started = time.perf_counter_ns()
    query_id = api.submit(sql, mode=mode)["queryId"]
    terminal = api.wait_state(query_id)
    completion = (time.perf_counter_ns() - started) / 1e6
    assert terminal["state"] == "SUCCEEDED", terminal
    rows, _, _ = get_rows(api, query_id)
    assert rows == expected, (mode, len(rows), len(expected), rows[:2], expected[:2])
    plan = api.call("GET", f"/v1/queries/{query_id}/plan")
    metrics = plan["metrics"]
    return {"completion_ms": round(completion, 3), "engine_ms": metrics["engineTotalMillis"],
            "source_rows": sum(metrics["fetchedRows"].values()), "source_cells": sum(metrics["fetchedCells"].values()),
            "rows": len(rows), "partitioned": plan["plan"]["partitioned"]}


def benchmark(api, sql, expected, name):
    samples = {"BASELINE": [], "OPTIMIZED": []}
    for pair in range(4):
        order = ["BASELINE", "OPTIMIZED"] if pair % 2 == 0 else ["OPTIMIZED", "BASELINE"]
        for mode in order:
            sample = run_query(api, sql, mode, expected)
            if pair:
                samples[mode].append(sample)
            print(f"{name} {'warmup' if pair == 0 else 'pair '+str(pair)} {mode}: {sample}", flush=True)
    for mode, values in samples.items():
        print(f"{name} {mode} median completion={statistics.median(item['completion_ms'] for item in values):.3f} ms", flush=True)
    return samples


def catalog_checks(api):
    actual = {table["name"]: table for table in api.call("GET", "/v1/catalog")}
    expected_counts = {"pg.commerce.olist_orders": 4, "mysql.billing.olist_payments": 3, "mongo.feedback.olist_reviews": 4,
                       "mysql.billing.olist_items": 7, "ops_pg.operations.assets": 7, "ops_pg.operations.maintenance_windows": 4,
                       "ops_mysql.operations.service_events": 7, "ops_mongo.operations.asset_signals": 7}
    for name, count in expected_counts.items():
        assert len(actual[name]["columns"]) == count, actual[name]
    assert "ops_pg.operations.internal_notes" not in actual
    assert actual["mysql.billing.olist_items"]["partitioned"] and not actual["ops_pg.operations.assets"]["partitioned"]
    assert any(column["name"] == "approved" and column["javaType"] == "Boolean" for column in actual["ops_pg.operations.maintenance_windows"]["columns"])
    assert api.submit("SELECT note_id FROM ops_pg.operations.internal_notes", expected=400)["code"] == "INVALID_REQUEST"
    assert api.submit("SELECT imaginary FROM ops_pg.operations.assets", expected=400)["code"] == "INVALID_REQUEST"
    run_query(api, "SELECT window_id,approved FROM ops_pg.operations.maintenance_windows ORDER BY window_id", "OPTIMIZED", [["1", True], ["2", False]])
    print(f"Catalog: {len(actual)} relations, {sum(len(t['columns']) for t in actual.values())} columns; inaccessible table excluded; boolean metadata verified", flush=True)
    return len(actual)


def admin_pg(sql):
    subprocess.run(["docker", "compose", "--env-file", "infra/.env", "-f", "infra/compose.yaml", "exec", "-T", "orders", "sh", "-c",
                    'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'], input=sql.encode(), cwd=ROOT, check=True, stdout=subprocess.DEVNULL)


def restart_discovery(api):
    # A trusted operator creates a disposable relation AFTER the existing app starts.
    table = "catalog_probe_" + uuid.uuid4().hex[:12]
    alias = "scratch_catalog"
    config_file = ARTIFACTS / f"{table}.json"
    admin_pg(f"CREATE TABLE operations.{table} (probe_id BIGINT PRIMARY KEY, device_ref BIGINT NOT NULL); INSERT INTO operations.{table} VALUES (1,2); GRANT SELECT ON operations.{table} TO fqe_reader;")
    previous = os.environ.get("FQE_CATALOG_FILE")
    second = None
    try:
        assert api.submit(f"SELECT probe_id FROM ops_pg.operations.{table}", expected=400)["code"] == "INVALID_REQUEST"
        api.stop()
        config = json.loads((ROOT / "backend/src/main/resources/catalog.json").read_text(encoding="utf-8-sig"))
        source = dict(next(source for source in config["jdbc"] if source["alias"] == "ops_pg"))
        source["alias"] = alias
        config_file.write_text(json.dumps({"jdbc": [source], "mongo": []}), encoding="utf-8")
        os.environ["FQE_CATALOG_FILE"] = str(config_file)
        second = ApiProcess()
        second.start()
        names = {table["name"] for table in second.call("GET", "/v1/catalog")}
        assert f"{alias}.operations.{table}" in names and f"{alias}.operations.assets" in names
        assert "pg.commerce.olist_orders" not in names
        assert f"{alias}.operations.internal_notes" not in names
        result = run_query(second, f"SELECT p.probe_id,a.asset_name FROM {alias}.operations.{table} p JOIN {alias}.operations.assets a ON p.device_ref=a.asset_id", "OPTIMIZED", [["1", "asset-0002"]])
        print(f"New alias and new table discovered after restart, different join-key names executed: {result}", flush=True)
        print(f"Custom configuration discovery: {discovery_time(second)}", flush=True)
    finally:
        if second:
            second.stop()
        if previous is None:
            os.environ.pop("FQE_CATALOG_FILE", None)
        else:
            os.environ["FQE_CATALOG_FILE"] = previous
        admin_pg(f"DROP TABLE operations.{table};")
        config_file.unlink(missing_ok=True)


def main():
    ARTIFACTS.mkdir(parents=True, exist_ok=True)
    api = ApiProcess()
    try:
        startup = api.start()
        discovered, milliseconds = discovery_time(api)
        assert catalog_checks(api) == discovered
        print(f"Startup {startup:.3f} ms; discovery {milliseconds} ms", flush=True)
        samples = {}
        for name, sql, filename in [("expanded_olist_items", ITEMS, "items-expected.json"), ("unrelated_operations", OPS, "operations-expected.json")]:
            expected = json.loads((DATA / filename).read_text(encoding="utf-8"))
            samples[name] = benchmark(api, sql, expected, name)
        (ARTIFACTS / "latest.json").write_text(json.dumps({"discovery_ms": milliseconds, "relations": discovered, "benchmarks": samples}, indent=2), encoding="utf-8")
        restart_discovery(api)
    finally:
        api.stop()


if __name__ == "__main__":
    main()
