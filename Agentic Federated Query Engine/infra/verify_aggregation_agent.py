"""Optional real local-model aggregation smoke test with an independent CSV oracle."""
# Learning walkthrough: Evaluates AI-generated aggregation against expected results, including the SQL validation path.
from collections import Counter
import json
from zipfile import ZipFile

from benchmark_agent import plan, execute
from verify_aggregation import OUT
from olist.load_olist import ARCHIVE, read_orders, read_reviews
from verify_api import ApiProcess


def main():
    with ZipFile(ARCHIVE) as archive:
        counts = Counter(review["rating"] for review in read_reviews(archive, read_orders(archive)))
    expected = [[str(rating), str(count)] for rating, count in sorted(counts.items())]
    api = ApiProcess()
    try:
        api.start()
        proposal, duration = plan(api, "From mongo.feedback.olist_reviews, count review records per rating. Return rating and review_count using COUNT(*) grouped by rating and sorted by rating ascending.")
        result = {"proposal": proposal, "planning_ms": round(duration, 3), "expected": expected, "correct": False}
        if proposal["status"] == "READY":
            rows, state, execution_ms = execute(api, proposal["sql"])
            result.update(rows=rows, state=state, execution_ms=round(execution_ms, 3), correct=rows == expected)
        print(json.dumps(result), flush=True)
        OUT.mkdir(parents=True, exist_ok=True)
        (OUT / "agent-smoke.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    finally:
        api.stop()


if __name__ == "__main__":
    main()
