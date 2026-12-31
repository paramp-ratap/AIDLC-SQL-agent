-- Learning walkthrough: Initializes the small payment fixture in MySQL and its source-side permissions.
CREATE TABLE billing.payments (
    order_id VARCHAR(64) NOT NULL,
    payment_seq BIGINT NOT NULL,
    amount DECIMAL(18, 2) NOT NULL,
    PRIMARY KEY (order_id, payment_seq)
);

INSERT INTO billing.payments (order_id, payment_seq, amount) VALUES
    ('A101', 1, 500.00),
    ('A101', 2, 250.00),
    ('B102', 1, 100.00),
    ('C103', 1, 0.00),
    ('C103', 2, 1500.00),
    ('D104', 1, 50.00);

-- The Docker image creates MYSQL_USER with database privileges. Narrow them to the demo table.
REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'fqe_reader'@'%';
GRANT SELECT ON billing.payments TO 'fqe_reader'@'%';
