package com.booking.booking;

import static com.booking.booking.BookingModels.*;
import static com.booking.booking.BookingService.*;
import static com.booking.booking.InventoryRepository.conflict;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 與預約、報到及付款共用場館交易鎖，核准取消與釋出時段須一起提交。 */
@Service
@Transactional
public class CancellationService {
    private final BookingService bookings;
    private final BookingRepository orders;
    private final CancellationPolicy policy;
    public CancellationService(BookingService bookings, BookingRepository orders, CancellationPolicy policy) {
        this.bookings=bookings; this.orders=orders; this.policy=policy;
    }

    public OrderResponse submitSpecialCancellation(UUID id, UUID member, CancellationRequest request) {
        bookings.lockAndExpire();
        var order=bookings.ownedOrder(id,member);
        bookings.assertCancellable(order);
        if (order.status()!=OrderStatus.CONFIRMED)
            throw conflict("ORDER_NOT_CONFIRMED","僅已確認的預約可提出特殊取消申請");
        if (policy.daysBefore(order.items(),bookings.now().toInstant())!=0)
            throw conflict("SPECIAL_CANCELLATION_SAME_DAY_ONLY","特殊取消申請僅限預約日當天，其他日期請使用一般取消");
        if (order.specialCancelStatus()!=SpecialCancelStatus.NONE)
            throw conflict("SPECIAL_CANCELLATION_EXISTS","此訂單已有特殊取消申請，請查詢審核狀態");
        orders.submitSpecialCancellation(id,request.reason());
        return find(id);
    }

    public OrderResponse reviewRefund(UUID id, UUID actor, RefundReviewRequest request) {
        bookings.lockAndExpire();
        var order=find(id); version(order,request.expectedVersion());
        if (order.status()!=OrderStatus.CANCELLED || order.paymentStatus()!=PaymentStatus.PAID
                || order.refundStatus()!=RefundStatus.PENDING_REVIEW)
            throw conflict("REFUND_NOT_REVIEWABLE","僅已付款、已取消且待退款審核的訂單可審核");
        boolean approve=request.resolvedDecision()==ReviewDecision.APPROVE;
        String note=note(request.reviewNote(),!approve);
        long amount=approvedAmount(order,approve,request.approvedRefundAmount());
        // 一般取消採政策建議金額，或由工作人員以特例核准全額。
        if (approve && amount!=order.totalAmount() && !Long.valueOf(amount).equals(order.suggestedRefundAmount()))
            throw bad("INVALID_REFUND_AMOUNT","一般退款核准金額須為政策建議金額或訂單全額");
        orders.reviewRefund(id,approve?RefundStatus.APPROVED:RefundStatus.REJECTED,amount,note,actor,bookings.now());
        return find(id);
    }

    public OrderResponse reviewSpecialCancellation(UUID id, UUID actor, SpecialCancellationReviewRequest request) {
        bookings.lockAndExpire();
        var order=find(id); version(order,request.expectedVersion());
        if (order.specialCancelStatus()!=SpecialCancelStatus.PENDING || order.status()!=OrderStatus.CONFIRMED)
            throw conflict("SPECIAL_CANCELLATION_NOT_PENDING","此訂單沒有待審核的特殊取消申請");
        boolean approve=request.decision()==ReviewDecision.APPROVE;
        String note=note(request.reviewNote(),!approve);
        long amount=approvedAmount(order,approve,request.approvedRefundAmount());
        if (approve) bookings.assertCancellable(order); // 審核時重新檢查，避免申請後已報到／已開始。
        RefundStatus refund=approve && amount>0 ? RefundStatus.APPROVED : order.refundStatus();
        orders.reviewSpecialCancellation(order,approve,approve?amount:null,refund,note,actor,bookings.now());
        return find(id);
    }

    private long approvedAmount(OrderResponse order, boolean approve, Long amount) {
        if (!approve) {
            if (amount!=null && amount!=0) throw bad("INVALID_REFUND_AMOUNT","不核准時不可填寫非零退款金額");
            return 0;
        }
        if (amount==null || amount<0 || amount>order.totalAmount())
            throw bad("INVALID_REFUND_AMOUNT","核定退款金額需為 0 至訂單總額的整數元");
        if (order.paymentStatus()!=PaymentStatus.PAID && amount!=0)
            throw bad("INVALID_REFUND_AMOUNT","未付款訂單的核定退款金額只能為 0");
        return amount;
    }
    private String note(String value, boolean required) {
        String note=value==null?null:value.strip();
        if (required && (note==null || note.isBlank())) throw bad("REVIEW_NOTE_REQUIRED","不核准時請填寫原因");
        return note==null || note.isBlank()?null:note;
    }
    private OrderResponse find(UUID id) { return orders.order(id).orElseThrow(()->missing("ORDER_NOT_FOUND","找不到訂單")); }
    private void version(OrderResponse order,long expected) {
        if (order.version()!=expected) throw conflict("VERSION_CONFLICT","訂單已更新，請重新取得最新版本");
    }
}
