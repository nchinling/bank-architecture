-- Saved payees (payment counterparties) per customer. Scoped by customer_ref so
-- a customer only ever sees their own payees. InnoDB + utf8mb4 for MySQL 8.
CREATE TABLE wire_payees (
    id                  BIGINT        NOT NULL AUTO_INCREMENT,
    customer_ref        VARCHAR(36)   NOT NULL,
    label               VARCHAR(100)  NOT NULL,
    destination_account VARCHAR(20)   NOT NULL,
    currency            VARCHAR(3)    NOT NULL,
    created_at          TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    INDEX idx_pay_payees_customer (customer_ref)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Seed a couple of payees so the Transfer page's "Saved payees" list is not
-- empty out of the box. Destination accounts match the seeded payment accounts.
INSERT INTO wire_payees (customer_ref, label, destination_account, currency) VALUES
    ('CUST-ALICE', 'Bob (Savings)',  'ACC-2001', 'SGD'),
    ('CUST-ALICE', 'Bob (Everyday)', 'ACC-2002', 'SGD'),
    ('CUST-BOB',   'Alice (Savings)', 'ACC-1001', 'SGD');
