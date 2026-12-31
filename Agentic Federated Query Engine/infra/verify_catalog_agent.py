"""Optional real local-model smoke evaluation over a non-Olist discovered catalog."""
# Learning walkthrough: Evaluates natural-language planning against the discovered catalog, using the earlier agent interface and known expected queries.
import json

from benchmark_agent import plan, execute
from verify_api import ApiProcess
from verify_catalog import DATA, ARTIFACTS

QUESTIONS = [
    ("maintenance", "From the configured PostgreSQL operations maintenance_windows table, show window_id and approved in that order, sorted by window_id ascending.", [["1", True], ["2", False]]),
    ("operations", "Use ops_pg.operations.assets, ops_mysql.operations.service_events and ops_mongo.operations.asset_signals. Join assets with service_events and asset_signals on asset_id. Show asset_id, region, event_id, cost, temperature_c and active in that order for criticality at least 3, duration_minutes greater than 60, temperature_c at least 75 and active equal to true. Sort by asset_id then event_id ascending. Return all matching rows.", json.loads((DATA / "operations-expected.json").read_text(encoding="utf-8"))),
]


def main():
    api = ApiProcess()
    results = []
    try:
        api.start()
        for name, question, expected in QUESTIONS:
            proposal, plan_ms = plan(api, question)
            result = {"case": name, "proposal": proposal, "planning_ms": round(plan_ms, 3), "correct": False}
            if proposal["status"] == "READY":
                rows, state, execution_ms = execute(api, proposal["sql"])
                result.update(correct=rows == expected, rows=len(rows) if rows is not None else None,
                              state=state, execution_ms=round(execution_ms, 3))
            print(json.dumps(result), flush=True)
            results.append(result)
    finally:
        api.stop()
    ARTIFACTS.mkdir(parents=True, exist_ok=True)
    (ARTIFACTS / "agent-smoke.json").write_text(json.dumps(results, indent=2), encoding="utf-8")
    print(f"Exact unrelated-domain AI answers: {sum(result['correct'] for result in results)}/{len(results)}", flush=True)


if __name__ == "__main__":
    main()
