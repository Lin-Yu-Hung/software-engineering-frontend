package com.booking.payment;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentRepository {
    public record Transaction(UUID id, UUID orderId, long amount, String status) { }
    private final JdbcTemplate jdbc;
    public PaymentRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void insert(UUID id, UUID orderId, String merchantTradeNo, long amount) {
        jdbc.update("INSERT INTO payment_transactions(id,order_id,merchant_trade_no,amount,status) VALUES (?,?,?,?,'INITIATED')",
                id, orderId, merchantTradeNo, amount);
    }
    /** 回傳這張訂單下一次付款是第幾次（從 1 開始）。須在交易內呼叫。 */
    public int nextAttempt(UUID orderId) {
        // 先鎖住訂單列，避免同一張訂單同時發起兩次付款時算出相同次數、產生重複的 MerchantTradeNo。
        jdbc.queryForObject("SELECT id FROM booking_orders WHERE id=? FOR UPDATE", UUID.class, orderId);
        return jdbc.queryForObject("SELECT COUNT(*) FROM payment_transactions WHERE order_id=?", Integer.class, orderId) + 1;
    }
    public Optional<Transaction> find(String merchantTradeNo) {
        return jdbc.query("SELECT id,order_id,amount,status FROM payment_transactions WHERE merchant_trade_no=?",
                (rs, row) -> new Transaction(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getLong(3), rs.getString(4)),
                merchantTradeNo).stream().findFirst();
    }
    public void record(UUID id, String status, String gatewayTradeNo, Integer rtnCode, String rtnMsg, String raw) {
        jdbc.update("""
                UPDATE payment_transactions SET status=?,gateway_trade_no=?,rtn_code=?,rtn_msg=?,raw_notify=?,notified_at=CURRENT_TIMESTAMP
                WHERE id=?""", status, cut(gatewayTradeNo, 20), rtnCode, cut(rtnMsg, 200), raw, id);
    }
    private static String cut(String value, int max) { return value == null || value.length() <= max ? value : value.substring(0, max); }
}
