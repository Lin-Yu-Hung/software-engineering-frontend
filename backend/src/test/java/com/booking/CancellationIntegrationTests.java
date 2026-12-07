package com.booking;

import static org.assertj.core.api.Assertions.*;
import com.jayway.jsonpath.JsonPath;
import java.time.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;

class CancellationIntegrationTests extends BookingApiTestSupport {
    private String memberPath(UUID id) { return "/orders/"+id; }
    private String staffPath(UUID id) { return "/backoffice/orders/"+id; }
    private UUID fixture(int days,boolean paid) throws Exception {
        UUID id=createdOrder();
        // Arrange clock boundaries directly in the isolated test DB; no production data is used.
        var at=LocalDate.now(ZoneId.of("Asia/Taipei")).plusDays(days).atTime(23,59,59).atZone(ZoneId.of("Asia/Taipei")).toOffsetDateTime();
        retime(id,at);
        jdbc.update("UPDATE booking_items SET unit_price=501 WHERE order_id=?",id);
        jdbc.update("UPDATE booking_orders SET total_amount=501,status=?,payment_status=?,expires_at=?,version=0 WHERE id=?",
                paid?"CONFIRMED":"PENDING_PAYMENT",paid?"PAID":"UNPAID",paid?null:OffsetDateTime.now().plusMinutes(10),id);
        if(paid) jdbc.update("UPDATE slot_claims SET expires_at=NULL WHERE order_id=?",id);
        return id;
    }
    private void retime(UUID id,OffsetDateTime at) {
        jdbc.update("DELETE FROM slot_claims WHERE order_id=?",id);
        jdbc.update("UPDATE booking_items SET start_at=?,end_at=? WHERE order_id=?",at,at.plusHours(1),id);
        jdbc.update("INSERT INTO slot_claims(court_id,start_at,order_id) SELECT court_id,start_at,order_id FROM booking_items WHERE order_id=?",id);
    }
    private long claims(UUID id) { return jdbc.queryForObject("SELECT count(*) FROM slot_claims WHERE order_id=?",Long.class,id); }
    private HttpResponse<String> cancel(UUID id) throws Exception { return send("POST",memberPath(id)+"/cancellations",Map.of("reason","行程變更"),token,null); }
    private HttpResponse<String> apply(UUID id) throws Exception { return send("POST",memberPath(id)+"/special-cancellation-requests",Map.of("reason","身體不適"),token,null); }
    private HttpResponse<String> special(UUID id,Object body,String auth) throws Exception { return send("POST",staffPath(id)+"/special-cancellation-reviews",body,auth,null); }
    private HttpResponse<String> refund(UUID id,Object body,String auth) throws Exception { return send("POST",staffPath(id)+"/refund-reviews",body,auth,null); }

    @Test void generalCancellationStoresServerQuoteAndReleasesInventoryIdempotently() throws Exception {
        for(int days:List.of(5,4,1)) {
            UUID id=fixture(days,true);long expected=days>=5?501:250;
            var before=send("GET",memberPath(id),null,token,null);status(before,200);
            assertThat(JsonPath.<Integer>read(before.body(),"$.cancellationPolicy.refundAmount")).isEqualTo((int)expected);
            var cancelled=cancel(id);status(cancelled,200);
            assertThat(JsonPath.<String>read(cancelled.body(),"$.status")).isEqualTo("CANCELLED");
            assertThat(JsonPath.<String>read(cancelled.body(),"$.refundStatus")).isEqualTo("PENDING_REVIEW");
            assertThat(JsonPath.<Integer>read(cancelled.body(),"$.suggestedRefundAmount")).isEqualTo((int)expected);
            assertThat(claims(id)).isZero();
            assertThat(cancel(id).body()).isEqualTo(cancelled.body());
            removeOwnedInventory();
        }
    }
    @Test void sameDayMemberCancellationIsBlockedEvenWhenCalledDirectly() throws Exception {
        for(boolean paid:List.of(true,false)) {
            UUID id=fixture(0,paid);
            code(cancel(id),409,"SAME_DAY_CANCELLATION_REQUIRED");assertThat(claims(id)).isEqualTo(1);
            if(!paid) code(apply(id),409,"ORDER_NOT_CONFIRMED");
            removeOwnedInventory();
        }
    }
    @Test void multiDayOrderCancellationUsesEarliestDayAndReleasesEveryClaim() throws Exception {
        var held=send("POST","/holds",Map.of("items",List.of(slot(COURT2,start.plusDays(5)),slot(COURT,start))),token,key());status(held,201);
        var created=send("POST","/orders",Map.of("holdId",id(held),"customer",customer(),"paymentMethod","CREDIT_CARD"),token,key());status(created,201);
        UUID id=id(created);
        jdbc.update("UPDATE booking_orders SET status='CONFIRMED',payment_status='PAID',expires_at=NULL,total_amount=502 WHERE id=?",id);
        jdbc.update("UPDATE booking_items SET unit_price=251 WHERE order_id=?",id);
        assertThat(claims(id)).isEqualTo(2);
        var response=cancel(id);status(response,200);
        assertThat(JsonPath.<Integer>read(response.body(),"$.suggestedRefundAmount")).isEqualTo(251);
        assertThat(JsonPath.<List<?>>read(response.body(),"$.items")).hasSize(2);assertThat(claims(id)).isZero();
    }
    @Test void unpaidGeneralCancellationNeverCreatesRefund() throws Exception {
        UUID id=fixture(1,false);var response=cancel(id);status(response,200);
        assertThat(JsonPath.<String>read(response.body(),"$.refundStatus")).isEqualTo("NOT_REQUIRED");
        assertThat(JsonPath.<Integer>read(response.body(),"$.suggestedRefundAmount")).isZero();
        code(refund(id,Map.of("expectedVersion",1,"approvedRefundAmount",0),adminToken),409,"REFUND_NOT_REVIEWABLE");
    }
    @Test void specialApplicationIsOwnedSameDayOnlyAndKeepsBookingValid() throws Exception {
        UUID id=fixture(1,true);code(apply(id),409,"SPECIAL_CANCELLATION_SAME_DAY_ONLY");
        retime(id,LocalDate.now(ZoneId.of("Asia/Taipei")).atTime(23,59,59).atZone(ZoneId.of("Asia/Taipei")).toOffsetDateTime());
        status(send("POST",memberPath(id)+"/special-cancellation-requests",Map.of("reason","他人"),otherToken,null),404);
        status(send("POST",memberPath(id)+"/special-cancellation-requests",Map.of("reason"," "),token,null),400);
        var response=apply(id);status(response,200);
        assertThat(JsonPath.<String>read(response.body(),"$.status")).isEqualTo("CONFIRMED");
        assertThat(JsonPath.<String>read(response.body(),"$.specialCancelStatus")).isEqualTo("PENDING");
        assertThat(JsonPath.<Boolean>read(response.body(),"$.cancellationPolicy.canRequestSpecialCancellation")).isFalse();
        assertThat(claims(id)).isEqualTo(1);
        code(apply(id),409,"SPECIAL_CANCELLATION_EXISTS");
        code(send("POST",staffPath(id)+"/cancellations",Map.of("reason","不可跳過審核"),adminToken,null),409,"SPECIAL_CANCELLATION_PENDING");
    }
    @Test void specialApprovalAtomicallyCancelsAndRecordsBoundedRefund() throws Exception {
        UUID id=fixture(0,true);status(apply(id),200);
        var response=special(id,Map.of("expectedVersion",1,"decision","APPROVE","approvedRefundAmount",123,"reviewNote","特殊情況核准"),adminToken);status(response,200);
        assertThat(JsonPath.<String>read(response.body(),"$.status")).isEqualTo("CANCELLED");
        assertThat(JsonPath.<String>read(response.body(),"$.specialCancelStatus")).isEqualTo("APPROVED");
        assertThat(JsonPath.<String>read(response.body(),"$.refundStatus")).isEqualTo("APPROVED");
        assertThat(JsonPath.<Integer>read(response.body(),"$.approvedRefundAmount")).isEqualTo(123);
        assertThat(JsonPath.<String>read(response.body(),"$.paymentStatus")).isEqualTo("PAID");
        assertThat(JsonPath.<String>read(response.body(),"$.cancellationReason")).isEqualTo("身體不適");
        assertThat(JsonPath.<String>read(response.body(),"$.reviewedBy")).isNotBlank();
        assertThat(JsonPath.<String>read(response.body(),"$.reviewedAt")).isNotBlank();
        assertThat(JsonPath.<Integer>read(response.body(),"$.version")).isEqualTo(2);assertThat(claims(id)).isZero();
    }
    @Test void rejectionRequiresReasonAndDoesNotReleaseInventory() throws Exception {
        UUID id=fixture(0,true);status(apply(id),200);
        code(special(id,Map.of("expectedVersion",1,"decision","REJECT"),adminToken),400,"REVIEW_NOTE_REQUIRED");
        var response=special(id,Map.of("expectedVersion",1,"decision","REJECT","reviewNote","不符合特殊取消條件"),adminToken);status(response,200);
        assertThat(JsonPath.<String>read(response.body(),"$.status")).isEqualTo("CONFIRMED");
        assertThat(JsonPath.<String>read(response.body(),"$.specialCancelStatus")).isEqualTo("REJECTED");
        assertThat(JsonPath.<String>read(response.body(),"$.refundStatus")).isEqualTo("NOT_REQUIRED");
        assertThat(claims(id)).isEqualTo(1);
        code(apply(id),409,"SPECIAL_CANCELLATION_EXISTS");
    }
    @Test void invalidAmountsAndDecisionsCannotAlterPendingApplication() throws Exception {
        UUID id=fixture(0,true);status(apply(id),200);
        for(Object amount:List.of(-1,502,250.5)) status(special(id,Map.of("expectedVersion",1,"decision","APPROVE","approvedRefundAmount",amount),adminToken),400);
        code(special(id,Map.of("expectedVersion",1,"decision","APPROVE"),adminToken),400,"INVALID_REFUND_AMOUNT");
        code(special(id,Map.of("expectedVersion",1,"decision","REJECT","approvedRefundAmount",1,"reviewNote","拒絕"),adminToken),400,"INVALID_REFUND_AMOUNT");
        status(special(id,Map.of("expectedVersion",1,"decision","INVALID","approvedRefundAmount",0),adminToken),400);
        assertThat(claims(id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT version FROM booking_orders WHERE id=?",Long.class,id)).isEqualTo(1);
    }
    @Test void reviewRechecksCheckInAndStartAfterApplication() throws Exception {
        UUID id=fixture(0,true);status(apply(id),200);
        jdbc.update("UPDATE booking_orders SET checked_in_at=CURRENT_TIMESTAMP,checked_in_by=? WHERE id=?",member,id);
        var body=Map.of("expectedVersion",1,"decision","APPROVE","approvedRefundAmount",100);
        code(special(id,body,adminToken),409,"ORDER_CHECKED_IN");
        jdbc.update("UPDATE booking_orders SET checked_in_at=NULL,checked_in_by=NULL WHERE id=?",id);
        retime(id,OffsetDateTime.now().minusSeconds(1));
        code(special(id,body,adminToken),409,"BOOKING_ALREADY_STARTED");assertThat(claims(id)).isEqualTo(1);
        code(apply(id),409,"BOOKING_ALREADY_STARTED");
    }
    @Test void onlyAdminCanReviewAndVersionMustBeLatest() throws Exception {
        UUID id=fixture(0,true);status(apply(id),200);
        var body=Map.of("expectedVersion",1,"decision","APPROVE","approvedRefundAmount",0);
        status(special(id,body,null),401);status(special(id,body,token),403);status(special(id,body,staffToken),403);
        code(special(id,Map.of("expectedVersion",0,"decision","APPROVE","approvedRefundAmount",0),adminToken),409,"VERSION_CONFLICT");
        var approved=special(id,body,adminToken);status(approved,200);
        assertThat(JsonPath.<String>read(approved.body(),"$.refundStatus")).isEqualTo("NOT_REQUIRED");
        code(special(id,body,adminToken),409,"VERSION_CONFLICT");
    }
    @Test void generalRefundCanUseSuggestedOrFullAmountAndRejectWithReason() throws Exception {
        for(int amount:List.of(250,501)) {
            UUID id=fixture(4,true);status(cancel(id),200);
            var response=refund(id,Map.of("expectedVersion",1,"approvedRefundAmount",amount),adminToken);status(response,200);
            assertThat(JsonPath.<String>read(response.body(),"$.refundStatus")).isEqualTo("APPROVED");
            assertThat(JsonPath.<Integer>read(response.body(),"$.approvedRefundAmount")).isEqualTo(amount);
            code(refund(id,Map.of("expectedVersion",2,"approvedRefundAmount",amount),adminToken),409,"REFUND_NOT_REVIEWABLE");
            removeOwnedInventory();
        }
        UUID id=fixture(4,true);status(cancel(id),200);
        code(refund(id,Map.of("expectedVersion",1,"approvedRefundAmount",251),adminToken),400,"INVALID_REFUND_AMOUNT");
        code(refund(id,Map.of("expectedVersion",1,"decision","REJECT"),adminToken),400,"REVIEW_NOTE_REQUIRED");
        var rejected=refund(id,Map.of("expectedVersion",1,"decision","REJECT","reviewNote","人工確認不予退款"),adminToken);status(rejected,200);
        assertThat(JsonPath.<String>read(rejected.body(),"$.refundStatus")).isEqualTo("REJECTED");
        assertThat(JsonPath.<Integer>read(rejected.body(),"$.approvedRefundAmount")).isZero();
    }
    @Test void generalReviewValidatesRolesAmountsAndStaleVersion() throws Exception {
        UUID id=fixture(4,true);status(cancel(id),200);
        var body=Map.of("expectedVersion",1,"approvedRefundAmount",250);
        status(refund(id,body,token),403);status(refund(id,body,staffToken),403);status(refund(id,body,null),401);
        code(refund(id,Map.of("expectedVersion",0,"approvedRefundAmount",250),adminToken),409,"VERSION_CONFLICT");
        for(Object amount:List.of(-1,502,250.5)) status(refund(id,Map.of("expectedVersion",1,"approvedRefundAmount",amount),adminToken),400);
        assertThat(jdbc.queryForObject("SELECT refund_status FROM booking_orders WHERE id=?",String.class,id)).isEqualTo("PENDING_REVIEW");
    }
    @Test void parallelReviewOnlyAppliesOneDecision() throws Exception {
        UUID id=fixture(0,true);status(apply(id),200);
        String path=staffPath(id)+"/special-cancellation-reviews";
        var a=client.sendAsync(request("POST",path,Map.of("expectedVersion",1,"decision","APPROVE","approvedRefundAmount",100),adminToken,null),HttpResponse.BodyHandlers.ofString());
        var b=client.sendAsync(request("POST",path,Map.of("expectedVersion",1,"decision","REJECT","reviewNote","不核准"),adminToken,null),HttpResponse.BodyHandlers.ofString());
        CompletableFuture.allOf(a,b).join();assertThat(List.of(a.join().statusCode(),b.join().statusCode())).containsExactlyInAnyOrder(200,409);
        var order=send("GET",memberPath(id),null,token,null);status(order,200);
        assertThat(JsonPath.<Integer>read(order.body(),"$.version")).isEqualTo(2);
        boolean cancelled=JsonPath.<String>read(order.body(),"$.status").equals("CANCELLED");
        assertThat(claims(id)).isEqualTo(cancelled?0:1);
    }
}
