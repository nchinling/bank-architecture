-- Issued credit cards (account-service, sandbox_account). InnoDB + utf8mb4 for MySQL 8.
-- card_ref is stored in full; masking happens only on output (Req 5.4), never at rest.
-- Money (credit_limit) as DECIMAL(19,2) per Req 7.7, 4.2.
CREATE TABLE issued_cards (
    id            BIGINT        NOT NULL AUTO_INCREMENT,
    card_ref      VARCHAR(36)   NOT NULL,
    customer_ref  VARCHAR(36)   NOT NULL,
    product_code  VARCHAR(40)   NOT NULL,   -- CARD_CASHBACK | CARD_MILES
    reward_type   VARCHAR(20)   NOT NULL,   -- CASHBACK | MILES
    credit_limit  DECIMAL(19,2) NOT NULL,   -- Req 7.7, 4.2
    status        VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE',
    created_at    TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uq_issued_cards_ref UNIQUE (card_ref),                     -- Req 4.2
    CONSTRAINT uq_issued_cards_owner_product UNIQUE (customer_ref, product_code), -- Req 4.5
    INDEX idx_issued_cards_customer (customer_ref)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
