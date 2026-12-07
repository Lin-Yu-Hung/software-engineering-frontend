package com.booking.booking;

import static com.booking.booking.BookingModels.*;
import static com.booking.venue.ScheduleModels.ZONE;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.stereotype.Component;

/** 日期以台灣日曆天計算，金額使用整數元，避免浮點數或逐時段捨入差異。 */
@Component
public class CancellationPolicy {
    private final Clock clock;
    public CancellationPolicy(Clock clock) { this.clock = clock; }

    public LocalDate bookingDate(List<Item> items) {
        return items.stream().map(item -> item.startAt().toInstant()).min(Comparator.naturalOrder())
                .orElseThrow(() -> new IllegalStateException("Order has no items")).atZone(ZONE).toLocalDate();
    }
    public long daysBefore(List<Item> items, Instant at) {
        return ChronoUnit.DAYS.between(at.atZone(ZONE).toLocalDate(), bookingDate(items));
    }
    public long refundAmount(List<Item> items, PaymentStatus payment, long total, Instant at) {
        if (payment != PaymentStatus.PAID) return 0;
        long days = daysBefore(items, at);
        return days >= 5 ? total : days >= 1 ? total / 2 : 0;
    }
    public CancellationPolicyResponse describe(OrderStatus status, PaymentStatus payment, long total,
            OffsetDateTime checkedInAt, SpecialCancelStatus special, List<Item> items) {
        Instant now = clock.instant();
        LocalDate date = bookingDate(items);
        long days = daysBefore(items, now);
        boolean paid = payment == PaymentStatus.PAID;
        if (status != OrderStatus.PENDING_PAYMENT && status != OrderStatus.CONFIRMED)
            return response(CancellationKind.NOT_APPLICABLE, "此訂單狀態無法取消", days, date, 0, 0, paid, false, false);
        if (checkedInAt != null)
            return response(CancellationKind.BLOCKED, "已完成報到，無法取消或申請", days, date, 0, 0, paid, false, false);
        if (items.stream().anyMatch(item -> !item.startAt().toInstant().isAfter(now)))
            return response(CancellationKind.BLOCKED, "預約已開始，無法取消或申請", days, date, 0, 0, paid, false, false);
        if (special == SpecialCancelStatus.PENDING)
            return response(CancellationKind.BLOCKED, "特殊取消申請審核中，預約仍有效", days, date, 0, 0, paid, false, false);
        if (days == 0) {
            boolean canRequest = status == OrderStatus.CONFIRMED && special == SpecialCancelStatus.NONE;
            String reason = special != SpecialCancelStatus.NONE ? "特殊取消申請已審核，不可重複提出"
                    : status == OrderStatus.PENDING_PAYMENT ? "當天待付款訂單不可直接取消，可放棄付款等待逾時釋出"
                    : "預約日當天不可直接取消，可提出特殊取消申請";
            return response(CancellationKind.SAME_DAY, reason, days, date, 0, 0, paid, false, canRequest);
        }
        int rate = days >= 5 ? 100 : 50;
        return response(CancellationKind.GENERAL, days >= 5 ? "預約日 5 天前（含）以上取消" : "預約日 1～4 天前取消",
                days, date, rate, refundAmount(items, payment, total, now), paid, true, false);
    }
    private CancellationPolicyResponse response(CancellationKind kind, String reason, long days, LocalDate date,
            int rate, long amount, boolean paid, boolean cancel, boolean special) {
        return new CancellationPolicyResponse(kind, reason, days, date, rate, amount, paid, cancel, special);
    }
}
