ALTER TABLE orders ADD COLUMN redis_reserved BOOLEAN;
ALTER TABLE orders ADD COLUMN compensation_started BOOLEAN NOT NULL DEFAULT FALSE;
CREATE INDEX idx_orders_recovery ON orders (status, created_at, id);

-- 모의 PG가 승인 응답 전달 전에 독립적으로 커밋하는 거래 기록
CREATE TABLE mock_pg_charges (
    request_id VARCHAR(100) PRIMARY KEY,
    method VARCHAR(20) NOT NULL,
    amount DECIMAL(19,2) NOT NULL,
    status VARCHAR(20) NOT NULL,
    transaction_id VARCHAR(100) UNIQUE
);
