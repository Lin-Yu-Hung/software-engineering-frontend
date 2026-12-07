ALTER TABLE booking_orders DROP CONSTRAINT booking_orders_refund_status_check;
ALTER TABLE booking_orders ADD CONSTRAINT booking_orders_refund_status_check
    CHECK (refund_status IN ('NOT_REQUIRED','PENDING_REVIEW','APPROVED','REFUNDED','REJECTED'));

ALTER TABLE booking_orders
    ADD COLUMN suggested_refund_amount BIGINT,
    ADD COLUMN approved_refund_amount BIGINT,
    ADD COLUMN special_cancel_status VARCHAR(20) NOT NULL DEFAULT 'NONE'
        CHECK (special_cancel_status IN ('NONE','PENDING','APPROVED','REJECTED')),
    ADD COLUMN special_cancel_reason VARCHAR(200),
    ADD COLUMN review_note VARCHAR(200),
    ADD COLUMN reviewed_by UUID REFERENCES users(id),
    ADD COLUMN reviewed_at TIMESTAMPTZ,
    ADD CONSTRAINT suggested_refund_amount_range
        CHECK (suggested_refund_amount BETWEEN 0 AND total_amount),
    ADD CONSTRAINT approved_refund_amount_range
        CHECK (approved_refund_amount BETWEEN 0 AND total_amount);

-- 舊取消紀錄以原取消時間回補建議金額，不以此次升版日期重新試算。
UPDATE booking_orders o SET suggested_refund_amount = CASE
    WHEN payment_status <> 'PAID' THEN 0
    WHEN ((SELECT MIN(start_at) AT TIME ZONE 'Asia/Taipei' FROM booking_items WHERE order_id=o.id)::date
          - (o.cancelled_at AT TIME ZONE 'Asia/Taipei')::date) >= 5 THEN total_amount
    WHEN ((SELECT MIN(start_at) AT TIME ZONE 'Asia/Taipei' FROM booking_items WHERE order_id=o.id)::date
          - (o.cancelled_at AT TIME ZONE 'Asia/Taipei')::date) >= 1 THEN total_amount / 2
    ELSE 0 END
WHERE status='CANCELLED';
