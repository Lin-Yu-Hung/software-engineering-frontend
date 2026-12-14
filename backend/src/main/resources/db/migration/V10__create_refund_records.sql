-- 綠界刷退紀錄：呼叫綠界之前先寫入 PROCESSING，避免重複退款
CREATE TABLE refund_records (
    id UUID PRIMARY KEY,
    payment_transaction_id UUID NOT NULL REFERENCES payment_transactions(id) ON DELETE CASCADE,
    amount BIGINT NOT NULL CHECK (amount > 0),
    -- UNKNOWN：逾時或回應無法解讀，不知道綠界有沒有退，需人工到廠商後台確認
    status VARCHAR(20) NOT NULL CHECK (status IN ('PROCESSING','SUCCESS','FAILED','UNKNOWN')),
    action VARCHAR(1) CHECK (action IN ('R','E','N')),
    rtn_code INT,
    rtn_msg VARCHAR(200),
    created_by UUID NOT NULL REFERENCES users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMPTZ
);
-- 同一筆付款只能有一筆未失敗的退款；失敗的不算，可以重試
CREATE UNIQUE INDEX uq_refund_per_transaction ON refund_records(payment_transaction_id) WHERE status <> 'FAILED';
