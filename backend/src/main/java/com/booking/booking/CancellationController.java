package com.booking.booking;

import static com.booking.booking.BookingModels.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@SecurityRequirement(name="bearerAuth")
@Tag(name="取消與退款審核", description="會員當天特殊取消申請及管理員人工審核；不執行綠界退刷")
public class CancellationController {
    private final CancellationService service;
    public CancellationController(CancellationService service) { this.service=service; }
    @PostMapping("/orders/{orderId}/special-cancellation-requests")
    @PreAuthorize("hasRole('MEMBER')")
    @Operation(summary="提出當天特殊取消申請", description="限本人已確認、未開始且未報到的預約，僅預約日當天可用。需填原因；審核前維持 CONFIRMED、不釋出時段。重複申請回 409。")
    public OrderResponse submit(Authentication auth,@PathVariable UUID orderId,@Valid @RequestBody CancellationRequest request) {
        return service.submitSpecialCancellation(orderId,UUID.fromString(auth.getName()),request);
    }
    @PostMapping("/backoffice/orders/{orderId}/refund-reviews")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary="審核一般取消退款", description="僅管理員（ADMIN）可用。需最新 expectedVersion；decision 省略為 APPROVE。核准金額限政策建議金額或全額；REJECT 必填 reviewNote。成功只標記審核結果，不代表已完成退款。")
    public OrderResponse refund(Authentication auth,@PathVariable UUID orderId,@Valid @RequestBody RefundReviewRequest request) {
        return service.reviewRefund(orderId,UUID.fromString(auth.getName()),request);
    }
    @PostMapping("/backoffice/orders/{orderId}/special-cancellation-reviews")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary="審核當天特殊取消申請", description="僅管理員（ADMIN）可用，需最新 expectedVersion 與 APPROVE／REJECT。核准必填 approvedRefundAmount（0 至已付總額），立即取消並釋出；拒絕必填 reviewNote，維持預約有效。核准時重驗開始時間及報到狀態。")
    public OrderResponse special(Authentication auth,@PathVariable UUID orderId,@Valid @RequestBody SpecialCancellationReviewRequest request) {
        return service.reviewSpecialCancellation(orderId,UUID.fromString(auth.getName()),request);
    }
}
