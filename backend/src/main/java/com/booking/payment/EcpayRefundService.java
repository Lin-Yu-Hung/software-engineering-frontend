package com.booking.payment;

import static com.booking.booking.BookingModels.*;
import static com.booking.booking.InventoryRepository.conflict;
import com.booking.booking.BookingRepository;
import com.booking.booking.BookingService;
import com.booking.common.BusinessException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 綠界信用卡刷退 (CreditDetail/DoAction)：管理員核准退款後才可執行。
 * 流程：交易內寫入 PROCESSING → 交易外呼叫綠界（避免網路等待時占住場館鎖）→ 交易內記錄結果。
 */
@Service
public class EcpayRefundService {
    private static final Logger log = LoggerFactory.getLogger(EcpayRefundService.class);

    public record RefundResult(String status, Integer rtnCode, String message, OrderResponse order) { }
    private record Job(UUID recordId, String merchantTradeNo, String tradeNo, long amount, long paidAmount) { }
    private record Reply(String action, int rtnCode, String rtnMsg) {
        boolean ok() { return rtnCode == 1; }
    }

    private final BookingService bookings;
    private final BookingRepository orders;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final String merchantId, hashKey, hashIv;
    private final URI doActionUrl;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public EcpayRefundService(BookingService bookings, BookingRepository orders, JdbcTemplate jdbc, PlatformTransactionManager manager,
            @Value("${app.ecpay.merchant-id}") String merchantId, @Value("${app.ecpay.hash-key}") String hashKey,
            @Value("${app.ecpay.hash-iv}") String hashIv,
            @Value("${app.ecpay.do-action-url:${ECPAY_DO_ACTION_URL:https://payment-stage.ecpay.com.tw/CreditDetail/DoAction}}") String doActionUrl) {
        this.bookings = bookings; this.orders = orders; this.jdbc = jdbc; this.transaction = new TransactionTemplate(manager);
        this.merchantId = merchantId; this.hashKey = hashKey; this.hashIv = hashIv; this.doActionUrl = URI.create(doActionUrl);
    }

    public RefundResult refund(UUID orderId, UUID actor) {
        Job job = transaction.execute(status -> reserve(orderId, actor));
        Reply reply;
        try {
            reply = callGateway(job);
        } catch (IOException | RuntimeException e) {
            log.warn("ECPay refund result unknown, order={}, MerchantTradeNo={}", orderId, job.merchantTradeNo(), e);
            return finish(orderId, job.recordId(), "UNKNOWN", null, null, "未取得綠界明確回應，請到廠商後台確認是否已退款");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return finish(orderId, job.recordId(), "UNKNOWN", null, null, "呼叫中斷，請到廠商後台確認是否已退款");
        }
        return finish(orderId, job.recordId(), reply.ok() ? "SUCCESS" : "FAILED", reply.action(), reply.rtnCode(), reply.rtnMsg());
    }

    /** 人工到綠界廠商後台查證後，結案「結果不明」的刷退（含程式中斷而停在 PROCESSING 超過 5 分鐘者）。 */
    public RefundResult resolve(UUID orderId, boolean refunded) {
        UUID recordId = transaction.execute(status -> {
            bookings.lockAndExpire();
            return jdbc.queryForList("""
                    SELECT r.id FROM refund_records r JOIN payment_transactions t ON t.id=r.payment_transaction_id
                    WHERE t.order_id=? AND (r.status='UNKNOWN'
                        OR (r.status='PROCESSING' AND r.created_at < CURRENT_TIMESTAMP - INTERVAL '5 minutes'))""",
                    UUID.class, orderId).stream().findFirst()
                    .orElseThrow(() -> conflict("REFUND_NOT_UNRESOLVED", "此訂單沒有待確認的刷退紀錄"));
        });
        return finish(orderId, recordId, refunded ? "SUCCESS" : "FAILED", null, null, "人工查證");
    }

    private Job reserve(UUID orderId, UUID actor) {
        bookings.lockAndExpire();
        var order = orders.order(orderId)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "找不到訂單"));
        if (order.status() != OrderStatus.CANCELLED || order.paymentStatus() != PaymentStatus.PAID
                || order.refundStatus() != RefundStatus.APPROVED
                || order.approvedRefundAmount() == null || order.approvedRefundAmount() <= 0)
            throw conflict("REFUND_NOT_EXECUTABLE", "僅已核准且金額大於 0 的退款可以執行刷退");
        var job = jdbc.query("""
                        SELECT id,merchant_trade_no,gateway_trade_no,amount FROM payment_transactions
                        WHERE order_id=? AND status='PAID'""",
                (rs, row) -> Map.entry(rs.getObject(1, UUID.class),
                        new Job(UUID.randomUUID(), rs.getString(2), rs.getString(3), order.approvedRefundAmount(), rs.getLong(4))),
                orderId).stream().findFirst()
                .orElseThrow(() -> conflict("NOT_ECPAY_PAYMENT", "此訂單不是綠界刷卡付款，請人工退款"));
        // 已在場館鎖內，先查再寫即可；唯一索引是最後防線。
        if (jdbc.queryForObject("SELECT COUNT(*) FROM refund_records WHERE payment_transaction_id=? AND status<>'FAILED'",
                Integer.class, job.getKey()) > 0)
            throw conflict("REFUND_IN_PROGRESS", "此訂單的刷退正在處理或結果待確認");
        jdbc.update("INSERT INTO refund_records(id,payment_transaction_id,amount,status,created_by) VALUES (?,?,?,'PROCESSING',?)",
                job.getValue().recordId(), job.getKey(), job.getValue().amount(), actor);
        return job.getValue();
    }

    /**
     * 不查詢關帳狀態（需要廠商後台的商家檢查碼），改為依序嘗試；綠界拒絕代表沒有任何變動，可安全換下一個動作。
     * R 退刷：已關帳或要關帳。全額退款被拒時，再以 E 取消關帳（要關帳）＋ N 放棄授權（尚未關帳）。
     * 部分退款只能用 R，尚未關帳時會失敗，隔天再試即可。
     */
    private Reply callGateway(Job job) throws IOException, InterruptedException {
        Reply refund = doAction(job, "R");
        if (refund.ok() || job.amount() != job.paidAmount()) return refund;
        doAction(job, "E"); // 已授權的交易沒有關帳可取消，被拒也要繼續嘗試 N
        Reply abandon = doAction(job, "N");
        return abandon.ok() ? abandon : refund;
    }

    private Reply doAction(Job job, String action) throws IOException, InterruptedException {
        var fields = new LinkedHashMap<String, String>();
        fields.put("MerchantID", merchantId);
        fields.put("MerchantTradeNo", job.merchantTradeNo());
        fields.put("TradeNo", job.tradeNo());
        fields.put("Action", action);
        fields.put("TotalAmount", Long.toString(job.amount()));
        fields.put("CheckMacValue", CheckMacValue.of(fields, hashKey, hashIv));
        String form = fields.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        var response = client.send(HttpRequest.newBuilder(doActionUrl).timeout(Duration.ofSeconds(20))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form)).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        // 回應是 key=value&... 格式（非 JSON）
        var body = new HashMap<String, String>();
        for (String pair : response.body().strip().split("&")) {
            int at = pair.indexOf('=');
            if (at > 0) body.put(pair.substring(0, at), pair.substring(at + 1));
        }
        if (response.statusCode() != 200 || !job.merchantTradeNo().equals(body.get("MerchantTradeNo")) || body.get("RtnCode") == null)
            throw new IOException("Unexpected ECPay response, HTTP " + response.statusCode());
        var reply = new Reply(action, Integer.parseInt(body.get("RtnCode").strip()), body.get("RtnMsg"));
        log.info("ECPay DoAction {} MerchantTradeNo={} RtnCode={} RtnMsg={}", action, job.merchantTradeNo(), reply.rtnCode(), reply.rtnMsg());
        return reply;
    }

    private RefundResult finish(UUID orderId, UUID recordId, String result, String action, Integer rtnCode, String message) {
        return transaction.execute(status -> {
            bookings.lockAndExpire();
            String note = message == null || message.length() <= 200 ? message : message.substring(0, 200);
            int updated = jdbc.update("""
                    UPDATE refund_records SET status=?,action=COALESCE(?,action),rtn_code=?,rtn_msg=?,completed_at=CURRENT_TIMESTAMP
                    WHERE id=? AND status IN ('PROCESSING','UNKNOWN')""", result, action, rtnCode, note, recordId);
            if (updated == 1 && result.equals("SUCCESS"))
                jdbc.update("UPDATE booking_orders SET refund_status='REFUNDED',version=version+1 WHERE id=?", orderId);
            return new RefundResult(result, rtnCode, note, orders.order(orderId).orElseThrow());
        });
    }
}
