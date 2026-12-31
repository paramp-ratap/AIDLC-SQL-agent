-- Learning walkthrough: Creates deterministic PostgreSQL benchmark relations used to compare scan strategies.
CREATE TABLE IF NOT EXISTS commerce.benchmark_orders (LIKE commerce.orders INCLUDING ALL);

INSERT INTO commerce.benchmark_orders (order_id, status, delivered_date, estimated_delivery_date)
SELECT 'BENCH-' || lpad(i::text, 4, '0'), 'delivered',
       CASE WHEN i % 10 = 1 THEN NULL
            WHEN i % 10 = 0 THEN DATE '2026-06-13'
            ELSE DATE '2026-06-10' END,
       DATE '2026-06-10'
FROM generate_series(1, 800) AS numbers(i)
ON CONFLICT (order_id) DO NOTHING;

GRANT SELECT ON commerce.benchmark_orders TO fqe_reader;
