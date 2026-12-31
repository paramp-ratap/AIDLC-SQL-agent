-- Learning walkthrough: Creates deterministic MySQL benchmark relations with matching identifiers for cross-source joins.
CREATE TABLE IF NOT EXISTS billing.benchmark_payments LIKE billing.payments;

INSERT IGNORE INTO billing.benchmark_payments (order_id, payment_seq, amount)
WITH RECURSIVE numbers AS (
    SELECT 1 AS i
    UNION ALL
    SELECT i + 1 FROM numbers WHERE i < 800
)
SELECT CONCAT('BENCH-', LPAD(i, 4, '0')), 1,
       CASE WHEN MOD(i, 10) = 0 THEN 1000.00 ELSE 50.00 END
FROM numbers;

GRANT SELECT ON billing.benchmark_payments TO 'fqe_reader'@'%';
