package com.booking;

import static org.assertj.core.api.Assertions.*;
import com.booking.payment.CheckMacValue;
import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 以本機假的綠界伺服器驗證刷退流程，不會連到綠界。 */
class RefundIntegrationTests extends BookingApiTestSupport {
    /** 假綠界只接受這些動作；其他回 RtnCode=0。 */
    private static final Set<String> accepted = new HashSet<>();
    private static final List<Map<String, String>> calls = new ArrayList<>();
    private static boolean broken;
    private static final HttpServer gateway = startGateway();

    private static HttpServer startGateway() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                var form = new HashMap<String, String>();
                for (String pair : new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8).split("&")) {
                    var parts = pair.split("=", 2);
                    form.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
                }
                calls.add(form);
                byte[] body = ("MerchantID=3002607&MerchantTradeNo=" + form.get("MerchantTradeNo") + "&RtnCode="
                        + (accepted.contains(form.get("Action")) ? "1&RtnMsg=OK" : "0&RtnMsg=rejected")).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(broken ? 500 : 200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) { throw new IllegalStateException(e); }
    }

    @DynamicPropertySource static void gatewayUrl(DynamicPropertyRegistry registry) {
        registry.add("app.ecpay.do-action-url", () -> "http://127.0.0.1:" + gateway.getAddress().getPort() + "/");
    }

    @BeforeEach void reset() { accepted.clear(); calls.clear(); broken = false; }

    /** 直接在測試資料庫布置「已取消、已核准退款」的刷卡訂單。 */
    private UUID approved(long amount) throws Exception {
        UUID id = createdOrder();
        jdbc.update("DELETE FROM slot_claims WHERE order_id=?", id);
        jdbc.update("""
                UPDATE booking_orders SET status='CANCELLED',payment_status='PAID',refund_status='APPROVED',
                total_amount=500,approved_refund_amount=?,expires_at=NULL,cancelled_at=CURRENT_TIMESTAMP WHERE id=?""", amount, id);
        jdbc.update("""
                INSERT INTO payment_transactions(id,order_id,merchant_trade_no,amount,status,gateway_trade_no)
                VALUES (?,?,?,500,'PAID','2611181200001234')""",
                UUID.randomUUID(), id, UUID.randomUUID().toString().replace("-", "").substring(0, 20));
        return id;
    }
    private HttpResponse<String> refund(UUID id, String auth) throws Exception {
        return send("POST", "/backoffice/orders/" + id + "/refunds/ecpay", null, auth, null);
    }
    private String result(HttpResponse<String> response) { status(response, 200); return JsonPath.read(response.body(), "$.status"); }
    private String refundStatus(UUID id) { return jdbc.queryForObject("SELECT refund_status FROM booking_orders WHERE id=?", String.class, id); }
    private List<String> actions() { return calls.stream().map(c -> c.get("Action")).toList(); }

    @Test void successfulRefundIsSignedAndCannotRunTwice() throws Exception {
        UUID id = approved(250); accepted.add("R");
        assertThat(result(refund(id, adminToken))).isEqualTo("SUCCESS");
        assertThat(refundStatus(id)).isEqualTo("REFUNDED");
        assertThat(calls).hasSize(1);
        assertThat(calls.get(0)).containsEntry("TotalAmount", "250").containsEntry("TradeNo", "2611181200001234");
        assertThat(CheckMacValue.verify(calls.get(0), "pwFHCqoQZGmho4w6", "EkRm7iFT261dpevs")).isTrue();
        code(refund(id, adminToken), 409, "REFUND_NOT_EXECUTABLE");
        assertThat(calls).hasSize(1);
    }

    @Test void uncapturedFullRefundFallsBackToAbandon() throws Exception {
        UUID id = approved(500); accepted.add("N");
        assertThat(result(refund(id, adminToken))).isEqualTo("SUCCESS");
        assertThat(actions()).containsExactly("R", "E", "N");
    }

    @Test void rejectedPartialRefundCanBeRetried() throws Exception {
        UUID id = approved(250);
        assertThat(result(refund(id, adminToken))).isEqualTo("FAILED");
        assertThat(actions()).containsExactly("R");
        assertThat(refundStatus(id)).isEqualTo("APPROVED");
        accepted.add("R");
        assertThat(result(refund(id, adminToken))).isEqualTo("SUCCESS");
    }

    @Test void unclearResponseBlocksRetryUntilResolved() throws Exception {
        UUID id = approved(500); broken = true;
        assertThat(result(refund(id, adminToken))).isEqualTo("UNKNOWN");
        code(refund(id, adminToken), 409, "REFUND_IN_PROGRESS");
        assertThat(calls).hasSize(1);
        var resolved = send("POST", "/backoffice/orders/" + id + "/refunds/ecpay/resolve", Map.of("refunded", true), adminToken, null);
        assertThat(result(resolved)).isEqualTo("SUCCESS");
        assertThat(refundStatus(id)).isEqualTo("REFUNDED");
    }

    @Test void onlyAdminCanRefundAndOnlyEcpayOrders() throws Exception {
        UUID id = approved(500);
        status(refund(id, staffToken), 403);
        status(refund(id, token), 403);
        jdbc.update("DELETE FROM payment_transactions WHERE order_id=?", id);
        code(refund(id, adminToken), 409, "NOT_ECPAY_PAYMENT");
        assertThat(calls).isEmpty();
    }
}
