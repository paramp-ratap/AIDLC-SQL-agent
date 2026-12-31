"""Expand Olist with actual order items and seed a reproducible unrelated IT operations domain."""
# Learning walkthrough: Generates SQL and BSON seed data from the original operations fixture and optionally historical Olist items. The independent Python oracle provides expected rows without relying on the Java engine.
import argparse
import hashlib
import json
from collections import Counter
from datetime import date, timedelta
from decimal import Decimal
from pathlib import Path
from zipfile import ZipFile

from olist.load_olist import ARCHIVE, ARCHIVE_SHA256, GENERATED, read_rows, read_orders, order_id, load_source

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "datasets/generated/catalog"
CENT = Decimal("0.01")


def money(value):
    original = Decimal(value)
    amount = original.quantize(CENT)
    if not amount.is_finite() or amount != original or amount < 0 or amount >= Decimal("10000000000000000"):
        raise ValueError("Unexpected item decimal")
    return amount


def olist_items():
    with ARCHIVE.open("rb") as file:
        if hashlib.file_digest(file, "sha256").hexdigest() != ARCHIVE_SHA256:
            raise ValueError("Wrong Olist archive")
    with ZipFile(ARCHIVE) as archive:
        orders = read_orders(archive)
        items = {}
        for row in read_rows(archive, "olist_order_items_dataset.csv"):
            key = order_id(row["order_id"])
            seq = int(row["order_item_id"])
            product = order_id(row["product_id"])
            seller = order_id(row["seller_id"])
            shipping = date.fromisoformat(row["shipping_limit_date"][:10])
            price, freight = money(row["price"]), money(row["freight_value"])
            if key not in orders or seq < 1 or (key, seq) in items:
                raise ValueError("Unexpected item key")
            items[key, seq] = (product, seller, shipping, price, freight)
    assert len(items) == 112650
    max_range = max(Counter(int(key[:2], 16) // 2 for key, _ in items).values())
    assert max_range <= 1000
    expected = []
    for (key, seq), (product, seller, shipping, price, freight) in sorted(items.items()):
        status, delivered, estimated = orders[key]
        if status == "delivered" and delivered is not None and delivered > estimated and price > 100 and freight > 10:
            expected.append([key, str(seq), product, f"{price:.2f}", f"{freight:.2f}"])
    path = OUT / "items.sql"
    with path.open("w", encoding="ascii", newline="\n") as sql:
        sql.write("""CREATE TABLE IF NOT EXISTS billing.olist_items (
 order_id VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 item_seq BIGINT NOT NULL CHECK (item_seq >= 1),
 product_id VARCHAR(32) NOT NULL, seller_id VARCHAR(32) NOT NULL,
 shipping_limit_date DATE NOT NULL, price DECIMAL(18,2) NOT NULL, freight_value DECIMAL(18,2) NOT NULL,
 PRIMARY KEY(order_id,item_seq)
);
START TRANSACTION;
""")
        batch = []
        for (key, seq), (product, seller, shipping, price, freight) in items.items():
            batch.append(f"('{key}',{seq},'{product}','{seller}','{shipping}',{price:.2f},{freight:.2f})")
            if len(batch) == 1000:
                write_items(sql, batch)
                batch.clear()
        if batch:
            write_items(sql, batch)
        sql.write("COMMIT;\nGRANT SELECT ON billing.olist_items TO 'fqe_reader'@'%';\nANALYZE TABLE billing.olist_items;\nSELECT COUNT(*) AS loaded_items FROM billing.olist_items;\n")
    load_source("payments", 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot billing', path)
    (OUT / "items-expected.json").write_text(json.dumps(expected), encoding="utf-8")
    print(f"Olist items {len(items)}, max range {max_range}, oracle evidence {len(expected)}", flush=True)


def write_items(sql, batch):
    sql.write("INSERT INTO billing.olist_items VALUES\n" + ",\n".join(batch) + "\nON DUPLICATE KEY UPDATE product_id=VALUES(product_id), seller_id=VALUES(seller_id), shipping_limit_date=VALUES(shipping_limit_date), price=VALUES(price), freight_value=VALUES(freight_value);\n")


def operations_fixture():
    regions = ["north", "south", "east", "west"]
    teams = ["platform", "network", "security"]
    assets = {i: (f"asset-{i:04}", regions[(i - 1) % 4], teams[i % 3], date(2020, 1, 1) + timedelta(days=i), 1 + i % 5, i * 10)
              for i in range(1, 601)}
    events = [(i, 1 + (i - 1) % 600, 1 + i % 5, (i * 7) % 240, Decimal(i * 137) / 100,
               ["repair", "inspection", "upgrade"][i % 3], date(2025, 1, 1) + timedelta(days=i % 365)) for i in range(1, 801)]
    signals = {i: {"_id": i, "asset_id": i, "temperature_c": 50 + i % 61, "alert_level": 1 + i % 4,
                   "active": i % 3 != 0, "sensor_type": ["cpu", "ambient"][i % 2], "observed_on": str(date(2025, 6, 1) + timedelta(days=i % 30))}
               for i in assets}
    # Independent Python loop over entities, with duplicate event records retained.
    expected = []
    for event, asset, severity, minutes, cost, category, event_date in sorted(events, key=lambda row: (row[1], row[0])):
        _, region, _, _, criticality, _ = assets[asset]
        signal = signals[asset]
        if criticality >= 3 and minutes > 60 and signal["temperature_c"] >= 75 and signal["active"]:
            expected.append([str(asset), region, str(event), f"{cost:.2f}", str(signal["temperature_c"]), True])
    assert expected and len(expected) < 1000
    schema = {"bsonType": "object", "required": list(signals[1]), "properties": {
        "_id": {"bsonType": ["int", "long"]}, "asset_id": {"bsonType": ["int", "long"]},
        "temperature_c": {"bsonType": ["int", "long"]}, "alert_level": {"bsonType": ["int", "long"]},
        "active": {"bsonType": "bool"}, "sensor_type": {"bsonType": "string"}, "observed_on": {"bsonType": "string"}}}
    return assets, events, signals, expected, schema


def operations():
    assets, events, signals, expected, schema = operations_fixture()
    pg = OUT / "ops-postgres.sql"
    pg.write_text("""BEGIN;
CREATE SCHEMA IF NOT EXISTS operations;
CREATE TABLE IF NOT EXISTS operations.assets (
 asset_id BIGINT PRIMARY KEY, asset_name TEXT NOT NULL, region TEXT NOT NULL, owner_team TEXT NOT NULL,
 commissioned_on DATE NOT NULL, criticality BIGINT NOT NULL, capacity BIGINT NOT NULL
);
INSERT INTO operations.assets VALUES\n""" + ",\n".join(f"({i},'{n}','{r}','{t}','{d}',{c},{v})" for i, (n,r,t,d,c,v) in assets.items()) + """
ON CONFLICT(asset_id) DO UPDATE SET asset_name=EXCLUDED.asset_name, region=EXCLUDED.region, owner_team=EXCLUDED.owner_team,
 commissioned_on=EXCLUDED.commissioned_on, criticality=EXCLUDED.criticality, capacity=EXCLUDED.capacity;
-- A separate discovered table exercises metadata without changing Java.
CREATE TABLE IF NOT EXISTS operations.maintenance_windows (window_id BIGINT PRIMARY KEY, asset_id BIGINT NOT NULL, starts_on DATE NOT NULL, approved BOOLEAN NOT NULL);
INSERT INTO operations.maintenance_windows VALUES (1,1,'2025-06-01',TRUE),(2,2,'2025-06-02',FALSE) ON CONFLICT DO NOTHING;
-- A private table is intentionally not granted to the discovery account.
CREATE TABLE IF NOT EXISTS operations.internal_notes (note_id BIGINT PRIMARY KEY, note TEXT NOT NULL);
GRANT USAGE ON SCHEMA operations TO fqe_reader;
GRANT SELECT ON operations.assets, operations.maintenance_windows TO fqe_reader;
COMMIT;
""", encoding="ascii")
    load_source("orders", 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"', pg)
    mysql = OUT / "ops-mysql.sql"
    mysql.write_text("""CREATE DATABASE IF NOT EXISTS operations;
CREATE TABLE IF NOT EXISTS operations.service_events (
 event_id BIGINT PRIMARY KEY, asset_id BIGINT NOT NULL, severity BIGINT NOT NULL, duration_minutes BIGINT NOT NULL,
 cost DECIMAL(18,2) NOT NULL, category VARCHAR(32) NOT NULL, event_date DATE NOT NULL, KEY(asset_id)
);
START TRANSACTION;
INSERT INTO operations.service_events VALUES\n""" + ",\n".join(f"({i},{a},{s},{m},{c:.2f},'{cat}','{d}')" for i,a,s,m,c,cat,d in events) + """
ON DUPLICATE KEY UPDATE asset_id=VALUES(asset_id),severity=VALUES(severity),duration_minutes=VALUES(duration_minutes),cost=VALUES(cost),category=VALUES(category),event_date=VALUES(event_date);
COMMIT;
GRANT SELECT ON operations.service_events TO 'fqe_reader'@'%';
""", encoding="ascii")
    load_source("payments", 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot', mysql)
    mongo = OUT / "ops-mongo.js"
    mongo.write_text("""const ops = db.getSiblingDB('operations');
const feedback = db.getSiblingDB('feedback');
feedback.grantPrivilegesToRole('fqe_reviews_reader', [{resource:{db:'feedback',collection:''},actions:['listCollections']}]);
const validator = {$jsonSchema:""" + json.dumps(schema) + """};
if (!ops.getCollectionInfos({name:'asset_signals'}).length) ops.createCollection('asset_signals', {validator});
const signals = """ + json.dumps(list(signals.values())) + """;
ops.asset_signals.bulkWrite(signals.map(s => ({replaceOne:{filter:{_id:s._id},replacement:s,upsert:true}})));
if (!ops.getRole('fqe_signal_reader')) ops.createRole({role:'fqe_signal_reader',privileges:[{resource:{db:'operations',collection:'asset_signals'},actions:['find']},{resource:{db:'operations',collection:''},actions:['listCollections']}],roles:[]});
if (!ops.getUser('fqe_reader')) ops.createUser({user:'fqe_reader',pwd:process.env.FQE_MONGO_READER_PASSWORD,roles:[{role:'fqe_signal_reader',db:'operations'}]});
print('Loaded signals: '+ops.asset_signals.countDocuments());
""", encoding="ascii")
    load_source("reviews", 'mongosh --quiet --authenticationDatabase admin --username "$MONGO_INITDB_ROOT_USERNAME" --password "$MONGO_INITDB_ROOT_PASSWORD" --file /dev/stdin', mongo)
    (OUT / "operations-expected.json").write_text(json.dumps(expected), encoding="utf-8")
    print(f"Operations assets={len(assets)}, events={len(events)}, signals={len(signals)}, oracle evidence={len(expected)}", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--operations-only", action="store_true", help="Seed the original synthetic domain without the downloaded Olist archive")
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    if not args.operations_only:
        olist_items()
    operations()
