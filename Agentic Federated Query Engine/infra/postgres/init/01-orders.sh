#!/bin/sh
# Learning walkthrough: Container bootstrap script initializes the PostgreSQL order fixture and source-side permissions.
set -e

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
    --set=reader_password="$FQE_POSTGRES_READER_PASSWORD" <<'SQL'
CREATE SCHEMA commerce;

CREATE TABLE commerce.orders (
    order_id TEXT PRIMARY KEY,
    status TEXT NOT NULL,
    delivered_date DATE,
    estimated_delivery_date DATE NOT NULL
);

INSERT INTO commerce.orders (order_id, status, delivered_date, estimated_delivery_date) VALUES
    ('A101', 'delivered', '2026-06-13', '2026-06-10'),
    ('B102', 'delivered', '2026-06-10', '2026-06-10'),
    ('C103', 'delivered', '2026-06-15', '2026-06-10'),
    ('D104', 'delivered', NULL, '2026-06-10'),
    ('E105', 'delivered', '2026-06-14', '2026-06-10');

CREATE ROLE fqe_reader LOGIN PASSWORD :'reader_password';
GRANT CONNECT ON DATABASE fqe_demo TO fqe_reader;
GRANT USAGE ON SCHEMA commerce TO fqe_reader;
GRANT SELECT ON commerce.orders TO fqe_reader;
ALTER ROLE fqe_reader SET default_transaction_read_only = on;
SQL
