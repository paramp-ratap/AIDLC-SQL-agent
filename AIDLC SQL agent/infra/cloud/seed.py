"""Provision only the dedicated public-demo databases and original synthetic records."""
# Learning walkthrough: Provisions synthetic source data and verifies limited runtime credentials. Each source can be seeded separately; secrets are read from ignored local settings.
import argparse
import os
from pathlib import Path
import re
import secrets
import sys
from urllib.parse import urlsplit

import certifi
import psycopg
from psycopg import sql
import pymysql
from pymongo import MongoClient, ReplaceOne

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "infra"))
from load_catalog_data import operations_fixture

CONFIG = ROOT / "infra/cloud/.env"
RUNTIME = ROOT / "infra/cloud/.env.runtime"
SOURCE_DB, METADATA_DB = "fqe_public_source", "fqe_public_metadata"
PG_READER, PG_WRITER = "fqe_public_reader", "fqe_public_jobs"


def read_env(path):
    values = {}
    if path.exists():
        for line in path.read_text(encoding="utf-8-sig").splitlines():
            key, separator, value = line.partition("=")
            if separator and re.fullmatch(r"[A-Z][A-Z0-9_]*", key.strip()):
                value = value.strip()
                if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
                    value = value[1:-1]
                values[key.strip()] = value
    return values


def require(values, key):
    value = values.get(key) or os.environ.get(key)
    if not value or "\n" in value or "\r" in value:
        raise ValueError(f"Missing or invalid setting {key}")
    return value


def save_runtime(values):
    temporary = RUNTIME.with_suffix(".runtime.tmp")
    temporary.write_text("".join(f"{key}={value}\n" for key, value in sorted(values.items())), encoding="utf-8")
    temporary.replace(RUNTIME)


def credentials(values):
    for key in ("FQE_POSTGRES_READER_PASSWORD", "FQE_METADATA_PASSWORD", "FQE_MYSQL_READER_PASSWORD", "FQE_API_TOKEN", "FQE_REVIEWER_TOKEN"):
        if not values.get(key):
            values[key] = secrets.token_hex(32)
    save_runtime(values)


def pg_seed(runtime, assets):
    owner_url = require(read_env(ROOT / ".env.local"), "DATABASE_URL_UNPOOLED")
    parsed = urlsplit(owner_url)
    if not parsed.hostname or "-pooler." in parsed.hostname:
        raise ValueError("Neon direct endpoint required for coordinator session locks")
    tls = {"sslmode": "verify-full", "sslrootcert": certifi.where(), "connect_timeout": 15}
    with psycopg.connect(owner_url, autocommit=True, **tls) as admin:
        for role, key in [(PG_READER, "FQE_POSTGRES_READER_PASSWORD"), (PG_WRITER, "FQE_METADATA_PASSWORD")]:
            if not admin.execute("SELECT 1 FROM pg_roles WHERE rolname=%s", (role,)).fetchone():
                admin.execute(sql.SQL("CREATE ROLE {} LOGIN PASSWORD {}").format(sql.Identifier(role), sql.Literal(runtime[key])))
        for database, role in [(SOURCE_DB, PG_READER), (METADATA_DB, PG_WRITER)]:
            if not admin.execute("SELECT 1 FROM pg_database WHERE datname=%s", (database,)).fetchone():
                admin.execute(sql.SQL("CREATE DATABASE {}").format(sql.Identifier(database)))
            admin.execute(sql.SQL("REVOKE CONNECT ON DATABASE {} FROM PUBLIC").format(sql.Identifier(database)))
            admin.execute(sql.SQL("GRANT CONNECT ON DATABASE {} TO {}").format(sql.Identifier(database), sql.Identifier(role)))
    with psycopg.connect(owner_url, dbname=SOURCE_DB, **tls) as conn:
        conn.execute("CREATE SCHEMA IF NOT EXISTS operations")
        conn.execute("""CREATE TABLE IF NOT EXISTS operations.assets (
 asset_id BIGINT PRIMARY KEY, asset_name TEXT NOT NULL, region TEXT NOT NULL, owner_team TEXT NOT NULL,
 commissioned_on DATE NOT NULL, criticality BIGINT NOT NULL, capacity BIGINT NOT NULL)""")
        with conn.cursor() as cursor:
            cursor.executemany("""INSERT INTO operations.assets VALUES (%s,%s,%s,%s,%s,%s,%s)
 ON CONFLICT(asset_id) DO UPDATE SET asset_name=EXCLUDED.asset_name,region=EXCLUDED.region,owner_team=EXCLUDED.owner_team,
 commissioned_on=EXCLUDED.commissioned_on,criticality=EXCLUDED.criticality,capacity=EXCLUDED.capacity""", [(i, *row) for i, row in assets.items()])
        conn.execute("CREATE TABLE IF NOT EXISTS operations.maintenance_windows (window_id BIGINT PRIMARY KEY, asset_id BIGINT NOT NULL, starts_on DATE NOT NULL, approved BOOLEAN NOT NULL)")
        conn.execute("INSERT INTO operations.maintenance_windows VALUES (1,1,'2025-06-01',TRUE),(2,2,'2025-06-02',FALSE) ON CONFLICT DO NOTHING")
        conn.execute(sql.SQL("GRANT USAGE ON SCHEMA operations TO {}").format(sql.Identifier(PG_READER)))
        conn.execute(sql.SQL("GRANT SELECT ON operations.assets, operations.maintenance_windows TO {}").format(sql.Identifier(PG_READER)))
    with psycopg.connect(owner_url, dbname=METADATA_DB, **tls) as conn:
        conn.execute(sql.SQL("GRANT USAGE, CREATE ON SCHEMA public TO {}").format(sql.Identifier(PG_WRITER)))
    for database, role, password, count in [(SOURCE_DB, PG_READER, runtime["FQE_POSTGRES_READER_PASSWORD"], True),
                                           (METADATA_DB, PG_WRITER, runtime["FQE_METADATA_PASSWORD"], False)]:
        with psycopg.connect(host=parsed.hostname, port=parsed.port or 5432, dbname=database, user=role, password=password, **tls) as conn:
            if count:
                assert conn.execute("SELECT COUNT(*) FROM operations.assets").fetchone()[0] == 600
                assert not conn.execute("SELECT has_table_privilege(current_user,'operations.assets','INSERT')").fetchone()[0]
            else:
                assert conn.execute("SELECT has_schema_privilege(current_user,'public','CREATE')").fetchone()[0]
    params = "connectTimeout=15&socketTimeout=15&sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory"
    base = f"jdbc:postgresql://{parsed.hostname}:{parsed.port or 5432}"
    runtime.update(FQE_POSTGRES_JDBC_URL=f"{base}/{SOURCE_DB}?{params}", FQE_POSTGRES_USERNAME=PG_READER,
                   FQE_METADATA_JDBC_URL=f"{base}/{METADATA_DB}?{params}", FQE_METADATA_USERNAME=PG_WRITER)
    save_runtime(runtime)
    print("Neon: 600 assets and two maintenance windows provisioned; separate metadata role verified; reader has no INSERT privilege.", flush=True)


def mysql_seed(config, runtime, events):
    host = require(config, "FQE_TIDB_ADMIN_HOST")
    port = int(config.get("FQE_TIDB_ADMIN_PORT") or 4000)
    admin = require(config, "FQE_TIDB_ADMIN_USER")
    prefix = config.get("FQE_TIDB_USER_PREFIX") or admin.rsplit(".", 1)[0]
    if not re.fullmatch(r"[A-Za-z0-9_-]+", prefix):
        raise ValueError("Invalid TiDB Starter user prefix")
    reader = f"{prefix}.fqe_reader"
    options = dict(host=host, port=port, connect_timeout=15, read_timeout=15, write_timeout=15,
                   ssl_ca=certifi.where(), ssl_verify_cert=True, ssl_verify_identity=True)
    conn = pymysql.connect(user=admin, password=require(config, "FQE_TIDB_ADMIN_PASSWORD"), **options)
    try:
        with conn.cursor() as cursor:
            cursor.execute("CREATE DATABASE IF NOT EXISTS operations")
            cursor.execute("""CREATE TABLE IF NOT EXISTS operations.service_events (
 event_id BIGINT PRIMARY KEY, asset_id BIGINT NOT NULL, severity BIGINT NOT NULL, duration_minutes BIGINT NOT NULL,
 cost DECIMAL(18,2) NOT NULL, category VARCHAR(32) NOT NULL, event_date DATE NOT NULL, KEY(asset_id))""")
            cursor.executemany("""INSERT INTO operations.service_events VALUES (%s,%s,%s,%s,%s,%s,%s)
 ON DUPLICATE KEY UPDATE asset_id=VALUES(asset_id),severity=VALUES(severity),duration_minutes=VALUES(duration_minutes),
 cost=VALUES(cost),category=VALUES(category),event_date=VALUES(event_date)""", events)
            cursor.execute("CREATE USER IF NOT EXISTS %s@'%%' IDENTIFIED BY %s REQUIRE SSL", (reader, runtime["FQE_MYSQL_READER_PASSWORD"]))
            cursor.execute("GRANT SELECT ON operations.service_events TO %s@'%%'", (reader,))
        conn.commit()
    finally:
        conn.close()
    conn = pymysql.connect(user=reader, password=runtime["FQE_MYSQL_READER_PASSWORD"], database="operations", **options)
    try:
        with conn.cursor() as cursor:
            cursor.execute("SELECT COUNT(*) FROM operations.service_events")
            assert cursor.fetchone()[0] == 800
            cursor.execute("SHOW GRANTS")
            grants = [row[0] for row in cursor.fetchall()]
            assert all("ALL PRIVILEGES" not in grant.upper() and "INSERT" not in grant.upper() for grant in grants)
    finally:
        conn.close()
    runtime.update(FQE_MYSQL_JDBC_URL=f"jdbc:mysql://{host}:{port}/operations?sslMode=VERIFY_IDENTITY&connectTimeout=15000&socketTimeout=15000&readOnlyPropagatesToServer=false",
                   FQE_MYSQL_USERNAME=reader)
    save_runtime(runtime)
    print("TiDB: 800 service events provisioned; TLS and read-only grants verified.", flush=True)


def mongo_seed(config, runtime, signals, schema):
    admin_uri = require(config, "FQE_ATLAS_ADMIN_URI")
    reader_uri = require(config, "FQE_MONGO_URI")
    if not admin_uri.startswith("mongodb+srv://") or not reader_uri.startswith("mongodb+srv://") or admin_uri == reader_uri:
        raise ValueError("Distinct Atlas SRV owner and reader URIs are required")
    with MongoClient(admin_uri, tls=True, tlsCAFile=certifi.where(), serverSelectionTimeoutMS=15000) as client:
        db = client["operations"]
        if "asset_signals" not in db.list_collection_names():
            db.create_collection("asset_signals", validator={"$jsonSchema": schema}, validationLevel="strict", validationAction="error")
        info = next(db.list_collections(filter={"name": "asset_signals"}))
        assert info["options"]["validator"]["$jsonSchema"] == schema
        db.asset_signals.bulk_write([ReplaceOne({"_id": row["_id"]}, row, upsert=True) for row in signals.values()])
    with MongoClient(reader_uri, tls=True, tlsCAFile=certifi.where(), serverSelectionTimeoutMS=15000) as client:
        db = client["operations"]
        assert db.asset_signals.count_documents({}) == 600
        assert next(db.list_collections(filter={"name": "asset_signals"}))["options"]["validator"]["$jsonSchema"] == schema
        authorizations = client.admin.command("connectionStatus")["authInfo"]["authenticatedUserRoles"]
        assert authorizations == [{"role": "read", "db": "operations"}], "Atlas reader must have only read on operations"
    runtime["FQE_MONGO_URI"] = reader_uri
    save_runtime(runtime)
    print("Atlas: 600 signals provisioned; validator and database-scoped read role verified.", flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", choices=["all", "neon", "tidb", "atlas"], default="all")
    args = parser.parse_args()
    runtime, config = read_env(RUNTIME), read_env(CONFIG)
    credentials(runtime)
    assets, events, signals, _, schema = operations_fixture()
    if args.source in ("all", "neon"):
        pg_seed(runtime, assets)
    if args.source in ("all", "tidb"):
        mysql_seed(config, runtime, events)
    if args.source in ("all", "atlas"):
        mongo_seed(config, runtime, signals, schema)
    print("Runtime settings saved to ignored infra/cloud/.env.runtime (values omitted).", flush=True)


if __name__ == "__main__":
    try:
        main()
    except Exception as failure:
        # Do not print driver errors or connection strings that may contain credentials.
        if isinstance(failure, ValueError) and str(failure).startswith(("Missing or invalid setting", "Neon direct", "Invalid TiDB", "Distinct Atlas")):
            print(str(failure), file=sys.stderr)
        else:
            print(f"Cloud provisioning failed: {type(failure).__name__}", file=sys.stderr)
        sys.exit(1)
