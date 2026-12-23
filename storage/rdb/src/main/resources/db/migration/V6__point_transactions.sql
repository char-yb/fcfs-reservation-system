CREATE TABLE point_transactions
(
    transaction_id VARCHAR(100) PRIMARY KEY,
    user_id        BIGINT NOT NULL,
    amount         BIGINT NOT NULL CHECK (amount > 0),
    status         VARCHAR(20) NOT NULL DEFAULT 'DEDUCTED' CHECK (status IN ('DEDUCTED', 'REFUNDED')),
    created_at     DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    refunded_at    DATETIME(3)
);
