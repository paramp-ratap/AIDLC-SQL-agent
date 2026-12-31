"""Validate the pinned Olist archive, build an independent oracle and seed local sources."""
# Learning walkthrough: Validates and transforms downloaded Olist CSV data into local source fixtures, preserving types and identifiers for independent correctness checks.

import argparse
import csv
from collections import Counter
from datetime import date
from decimal import Decimal
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[2]
ARCHIVE = ROOT / "datasets/raw/olist-v2.zip"
GENERATED = ROOT / "datasets/generated/olist"
ARCHIVE_SHA256 = "967e41e04fc306fe604e2a693f488995a8b41e5047418f8a5c8e4abd6deca784"
KEY_PATTERN = re.compile(r"[0-9a-f]{32}")
STATUS_PATTERN = re.compile(r"[a-z]{1,32}")
CENT = Decimal("0.01")


def read_rows(archive, name):
    with io.TextIOWrapper(archive.open(name), encoding="utf-8", newline="") as member:
        yield from csv.DictReader(member)


def order_id(value):
    if not KEY_PATTERN.fullmatch(value):
        raise ValueError("Invalid lowercase hexadecimal order identifier")
    return value


def parse_date(value):
    return date.fromisoformat(value[:10]) if value else None


def read_orders(archive):
    orders = {}
    for row in read_rows(archive, "olist_orders_dataset.csv"):
        key = order_id(row["order_id"])
        status = row["order_status"]
        delivered = parse_date(row["order_delivered_customer_date"])
        estimated = parse_date(row["order_estimated_delivery_date"])
        if key in orders or not STATUS_PATTERN.fullmatch(status) or estimated is None:
            raise ValueError("Invalid or duplicate order record")
        orders[key] = (status, delivered, estimated)
    return orders


def read_payments(archive, orders):
    payments = {}
    for row in read_rows(archive, "olist_order_payments_dataset.csv"):
        key = order_id(row["order_id"])
        sequence = int(row["payment_sequential"])
        original = Decimal(row["payment_value"])
        amount = original.quantize(CENT)
        if key not in orders or sequence < 1 or (key, sequence) in payments:
            raise ValueError("Invalid or duplicate payment key")
        if not amount.is_finite() or amount < 0 or original != amount or amount >= Decimal("10000000000000000"):
            raise ValueError("Payment outside exact DECIMAL(18,2) domain")
        payments[key, sequence] = amount
    return payments


def read_reviews(archive, orders):
    reviews = []
    for ordinal, row in enumerate(read_rows(archive, "olist_order_reviews_dataset.csv"), start=1):
        key = order_id(row["order_id"])
        review_id = order_id(row["review_id"])
        rating = int(row["review_score"])
        if key not in orders or not 1 <= rating <= 5:
            raise ValueError("Invalid review order reference or score")
        reviews.append({"_id": ordinal, "order_id": key, "review_id": review_id, "rating": rating})
    return reviews


def digest(rows):
    hasher = hashlib.sha256()
    for key, sequence, amount in rows:
        hasher.update(f"{key}|{sequence}|{amount:.2f}\n".encode("ascii"))
    return hasher.hexdigest()


def digest_three(rows):
    hasher = hashlib.sha256()
    for key, sequence, record_id, amount, rating in rows:
        hasher.update(f"{key}|{sequence}|{record_id}|{amount:.2f}|{rating}\n".encode("ascii"))
    return hasher.hexdigest()


def first_join_rows(populations):
    """Independent multiplicity calculation for the two smallest inputs in each range."""
    buckets = [[Counter() for _ in range(128)] for _ in populations]
    for source, counts in enumerate(populations):
        for key, count in counts.items():
            buckets[source][int(key[:2], 16) // 2][key] = count
    total = 0
    for partition in range(128):
        counts = [source[partition] for source in buckets]
        first, second, _ = sorted(range(3), key=lambda i: (sum(counts[i].values()), i))
        total += sum(count * counts[second][key] for key, count in counts[first].items())
    return total


def oracle(orders, payments, reviews):
    late = {key for key, (_, delivered, estimated) in orders.items()
            if delivered is not None and delivered > estimated}
    positive = {(key, sequence): amount for (key, sequence), amount in payments.items() if amount > 0}
    matched = [(key, sequence, amount) for (key, sequence), amount in positive.items()
               if key in late and orders[key][0] == "delivered"]
    matched.sort()
    top_ten = sorted(matched, key=lambda row: (-row[2], row[0], row[1]))[:10]
    order_ranges = Counter(int(key[:2], 16) // 2 for key in orders)
    payment_ranges = Counter(int(key[:2], 16) // 2 for key, _ in payments)
    review_ranges = Counter(int(review["order_id"][:2], 16) // 2 for review in reviews)
    review_ids = Counter(review["review_id"] for review in reviews)
    review_counts = Counter(review["order_id"] for review in reviews)
    low_reviews = {}
    for review in reviews:
        if review["rating"] <= 2:
            low_reviews.setdefault(review["order_id"], []).append(review)
    low_counts = Counter({key: len(rows) for key, rows in low_reviews.items()})
    payment_counts = Counter(key for key, _ in payments)
    positive_counts = Counter(key for key, _ in positive)
    order_counts = Counter({key: 1 for key in orders})
    late_counts = Counter({key: 1 for key in late})
    matched_three = sorted((key, sequence, review["_id"], amount, review["rating"])
                           for key, sequence, amount in matched for review in low_reviews.get(key, []))
    three_top_ten = sorted(matched_three, key=lambda row: (-row[3], row[0], row[1], row[2]))[:10]
    three_ranges = Counter()
    for key, count in payment_counts.items():
        three_ranges[int(key[:2], 16) // 2] += count * review_counts[key]
    stats = {
        "archive_sha256": ARCHIVE_SHA256,
        "orders": len(orders),
        "payments": len(payments),
        "late_orders": len(late),
        "positive_payments": len(positive),
        "baseline_join_rows": len(payments),
        "optimized_join_rows": sum(key in late for key, _ in positive),
        "evidence_count": len(matched),
        "evidence_sha256": digest(matched),
        "top10_sha256": digest(top_ten),
        "max_order_range_rows": max(order_ranges.values()),
        "max_payment_range_rows": max(payment_ranges.values()),
        "reviews": len(reviews),
        "repeated_review_identifiers": sum(count > 1 for count in review_ids.values()),
        "surplus_review_id_occurrences": len(reviews) - len(review_ids),
        "low_reviews": sum(low_counts.values()),
        "max_review_range_rows": max(review_ranges.values()),
        "max_three_join_range_rows": max(three_ranges.values()),
        "three_baseline_join_rows": sum(three_ranges.values()),
        "three_optimized_join_rows": sum(positive_counts[key] * low_counts[key] for key in late),
        "three_baseline_first_join_rows": first_join_rows([order_counts, payment_counts, review_counts]),
        "three_optimized_first_join_rows": first_join_rows([late_counts, positive_counts, low_counts]),
        "three_evidence_count": len(matched_three),
        "three_distinct_orders": len({row[0] for row in matched_three}),
        "three_evidence_sha256": digest_three(matched_three),
        "three_top10_sha256": digest_three(three_top_ten),
    }
    if (len(orders), len(payments), len(matched)) != (99_441, 103_886, 6_786):
        raise ValueError("Dataset cardinality differs from the pinned foundation measurements")
    if (len(reviews), sum(low_counts.values()), len(matched_three), stats["three_distinct_orders"]) != (99_224, 14_575, 4_162, 3_985):
        raise ValueError("Three-source result differs from pinned foundation measurements")
    if max(stats["max_order_range_rows"], stats["max_payment_range_rows"], stats["max_review_range_rows"],
           stats["max_three_join_range_rows"]) > 1000:
        raise ValueError("A historical range exceeds the engine's local scan limit")
    return stats


def write_postgres(orders, path):
    with path.open("w", encoding="utf-8", newline="") as out:
        out.write("""BEGIN;
CREATE TABLE IF NOT EXISTS commerce.olist_orders (
    order_id VARCHAR(32) COLLATE "C" PRIMARY KEY CHECK (order_id ~ '^[0-9a-f]{32}$'),
    status VARCHAR(32) NOT NULL,
    delivered_date DATE,
    estimated_delivery_date DATE NOT NULL
);
CREATE TEMP TABLE olist_order_stage (LIKE commerce.olist_orders) ON COMMIT DROP;
COPY olist_order_stage (order_id, status, delivered_date, estimated_delivery_date) FROM STDIN WITH (FORMAT csv);
""")
        writer = csv.writer(out, lineterminator="\n")
        for key, (status, delivered, estimated) in orders.items():
            writer.writerow((key, status, delivered, estimated))
        out.write("""\\.
INSERT INTO commerce.olist_orders SELECT * FROM olist_order_stage
ON CONFLICT (order_id) DO UPDATE SET status=EXCLUDED.status, delivered_date=EXCLUDED.delivered_date,
    estimated_delivery_date=EXCLUDED.estimated_delivery_date;
GRANT SELECT ON commerce.olist_orders TO fqe_reader;
COMMIT;
ANALYZE commerce.olist_orders;
SELECT COUNT(*) AS loaded_orders FROM commerce.olist_orders;
""")


def write_mysql(payments, path):
    with path.open("w", encoding="ascii", newline="\n") as out:
        out.write("""CREATE TABLE IF NOT EXISTS billing.olist_payments (
    order_id VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    payment_seq BIGINT NOT NULL CHECK (payment_seq >= 1),
    amount DECIMAL(18, 2) NOT NULL CHECK (amount >= 0),
    PRIMARY KEY (order_id, payment_seq)
);
START TRANSACTION;
""")
        batch = []
        for (key, sequence), amount in payments.items():
            # The identifier, integer and exact decimal have already been validated.
            batch.append(f"('{key}', {sequence}, {amount:.2f})")
            if len(batch) == 1000:
                insert_payments(out, batch)
                batch.clear()
        if batch:
            insert_payments(out, batch)
        out.write("""COMMIT;
GRANT SELECT ON billing.olist_payments TO 'fqe_reader'@'%';
ANALYZE TABLE billing.olist_payments;
SELECT COUNT(*) AS loaded_payments FROM billing.olist_payments;
""")


def insert_payments(out, batch):
    out.write("INSERT INTO billing.olist_payments (order_id, payment_seq, amount) VALUES\n")
    out.write(",\n".join(batch))
    out.write("\nAS incoming ON DUPLICATE KEY UPDATE amount=incoming.amount;\n")


def write_mongo(reviews, path):
    with path.open("w", encoding="ascii", newline="\n") as out:
        for review in reviews:
            out.write(json.dumps(review, separators=(",", ":")) + "\n")


def load_source(service, command, sql_file):
    compose = ["docker", "compose", "--env-file", "infra/.env", "-f", "infra/compose.yaml"]
    if service == "reviews":
        compose += ["--profile", "mongo"]
    compose += ["exec", "-T", service, "sh", "-c", command]
    with sql_file.open("rb") as data:
        subprocess.run(compose, cwd=ROOT, stdin=data, check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--prepare-only", action="store_true", help="Validate and generate local files without loading databases")
    parser.add_argument("--with-reviews", action="store_true", help="Also load the reviews collection into local MongoDB")
    args = parser.parse_args()
    with ARCHIVE.open("rb") as archive_file:
        if hashlib.file_digest(archive_file, "sha256").hexdigest() != ARCHIVE_SHA256:
            raise ValueError("Unexpected Olist archive SHA-256")
    with ZipFile(ARCHIVE) as archive:
        orders = read_orders(archive)
        payments = read_payments(archive, orders)
        reviews = read_reviews(archive, orders)
    stats = oracle(orders, payments, reviews)
    GENERATED.mkdir(parents=True, exist_ok=True)
    postgres_sql = GENERATED / "orders.sql"
    mysql_sql = GENERATED / "payments.sql"
    mongo_json = GENERATED / "reviews.jsonl"
    write_postgres(orders, postgres_sql)
    write_mysql(payments, mysql_sql)
    write_mongo(reviews, mongo_json)
    (GENERATED / "oracle.properties").write_text(
        "".join(f"{key}={value}\n" for key, value in stats.items()), encoding="ascii")
    for key, value in stats.items():
        print(f"{key}={value}", flush=True)
    if not args.prepare_only:
        load_source("orders", 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"', postgres_sql)
        load_source("payments", 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot billing', mysql_sql)
        if args.with_reviews:
            load_source("reviews", 'mongoimport --quiet --authenticationDatabase admin --username "$MONGO_INITDB_ROOT_USERNAME" '
                        '--password "$MONGO_INITDB_ROOT_PASSWORD" --db feedback --collection olist_reviews --mode upsert --stopOnError', mongo_json)


if __name__ == "__main__":
    main()
