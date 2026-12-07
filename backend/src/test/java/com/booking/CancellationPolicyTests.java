package com.booking;

import static com.booking.booking.BookingModels.*;
import static org.assertj.core.api.Assertions.*;
import com.booking.booking.CancellationPolicy;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class CancellationPolicyTests {
    private static final OffsetDateTime START=OffsetDateTime.parse("2026-12-10T18:00:00+08:00");
    private Item item(OffsetDateTime at,long price) { return new Item(UUID.randomUUID(),UUID.randomUUID(),at,at.plusHours(1),price); }
    private CancellationPolicy policy(String now) { return new CancellationPolicy(Clock.fixed(OffsetDateTime.parse(now).toInstant(),ZoneOffset.UTC)); }
    private CancellationPolicyResponse describe(String now,PaymentStatus paid,OffsetDateTime checked,SpecialCancelStatus special,List<Item> items,long total) {
        return policy(now).describe(OrderStatus.CONFIRMED,paid,total,checked,special,items);
    }
    private CancellationPolicyResponse describe(String now) {
        return describe(now,PaymentStatus.PAID,null,SpecialCancelStatus.NONE,List.of(item(START,501)),501);
    }
    @Test void taipeiMidnightChangesFiveDaysToFourNotElapsedHours() {
        var five=describe("2026-12-05T23:59:59.999999+08:00");
        assertThat(five.daysBefore()).isEqualTo(5);assertThat(five.rate()).isEqualTo(100);assertThat(five.refundAmount()).isEqualTo(501);
        var four=describe("2026-12-06T00:00:00+08:00");
        assertThat(four.daysBefore()).isEqualTo(4);assertThat(four.rate()).isEqualTo(50);assertThat(four.refundAmount()).isEqualTo(250);
    }
    @Test void oneDayAndSameDayAreSeparatedAtTaipeiMidnight() {
        assertThat(describe("2026-12-09T23:59:59+08:00").canCancel()).isTrue();
        var today=describe("2026-12-10T00:00:00+08:00");
        assertThat(today.kind()).isEqualTo(CancellationKind.SAME_DAY);assertThat(today.canCancel()).isFalse();
        assertThat(today.canRequestSpecialCancellation()).isTrue();
    }
    @Test void timeOffsetDoesNotChangeTaipeiCalendarCalculation() {
        assertThat(describe("2026-12-05T16:00:00Z")).isEqualTo(describe("2026-12-06T00:00:00+08:00"));
    }
    @Test void earliestOfMultipleDaysAndWholeTotalAreUsedBeforeRounding() {
        var items=List.of(item(START.plusDays(5),251),item(START,251));
        var quote=describe("2026-12-06T12:00:00+08:00",PaymentStatus.PAID,null,SpecialCancelStatus.NONE,items,502);
        assertThat(quote.bookingDate()).isEqualTo(LocalDate.of(2026,12,10));assertThat(quote.refundAmount()).isEqualTo(251);
    }
    @Test void exactStartAndCheckInBlockBothOperations() {
        assertThat(describe("2026-12-10T18:00:00+08:00").kind()).isEqualTo(CancellationKind.BLOCKED);
        var checked=describe("2026-12-09T18:00:00+08:00",PaymentStatus.PAID,START.minusHours(1),SpecialCancelStatus.NONE,List.of(item(START,501)),501);
        assertThat(checked.canCancel()).isFalse();assertThat(checked.canRequestSpecialCancellation()).isFalse();
    }
    @Test void unpaidQuoteIsZeroAndPendingPaymentCannotApplyForSpecialCancellation() {
        var unpaid=describe("2026-12-05T12:00:00+08:00",PaymentStatus.UNPAID,null,SpecialCancelStatus.NONE,List.of(item(START,501)),501);
        assertThat(unpaid.refundAmount()).isZero();
        var pending=policy("2026-12-10T12:00:00+08:00").describe(OrderStatus.PENDING_PAYMENT,PaymentStatus.UNPAID,501,null,SpecialCancelStatus.NONE,List.of(item(START,501)));
        assertThat(pending.canCancel()).isFalse();assertThat(pending.canRequestSpecialCancellation()).isFalse();
    }
    @Test void pendingOrReviewedSpecialRequestCannotBeSubmittedAgain() {
        for(var special:List.of(SpecialCancelStatus.PENDING,SpecialCancelStatus.APPROVED,SpecialCancelStatus.REJECTED)) {
            var quote=describe("2026-12-10T12:00:00+08:00",PaymentStatus.PAID,null,special,List.of(item(START,501)),501);
            assertThat(quote.canCancel()).isFalse();assertThat(quote.canRequestSpecialCancellation()).isFalse();
        }
    }
    @Test void integerCalculationDoesNotOverflowForLargeTotals() {
        var p=policy("2026-12-06T12:00:00+08:00");
        assertThat(p.refundAmount(List.of(item(START,501)),PaymentStatus.PAID,Long.MAX_VALUE,Instant.parse("2026-12-06T04:00:00Z"))).isEqualTo(Long.MAX_VALUE/2);
    }
}
