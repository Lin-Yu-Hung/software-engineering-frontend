package com.booking.payment;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/backoffice/orders/{orderId}/refunds/ecpay")
@PreAuthorize("hasRole('ADMIN')")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "綠界刷退", description = "管理員核准退款後，呼叫綠界將款項退回顧客信用卡")
public class RefundController {
    public record ResolveRequest(@NotNull Boolean refunded) { }

    private final EcpayRefundService service;
    public RefundController(EcpayRefundService service) { this.service = service; }

    @PostMapping
    @Operation(summary = "執行綠界刷退", description = "僅管理員（ADMIN）。訂單需 refundStatus=APPROVED，金額取後端核定值。回應 status：SUCCESS（訂單改為 REFUNDED）、FAILED（可再試）、UNKNOWN（需到廠商後台確認後用 resolve 結案）。")
    public EcpayRefundService.RefundResult refund(Authentication auth, @PathVariable UUID orderId) {
        return service.refund(orderId, UUID.fromString(auth.getName()));
    }

    @PostMapping("/resolve")
    @Operation(summary = "結案結果不明的刷退", description = "僅管理員（ADMIN）。先到綠界廠商後台查證，refunded=true 表示已退款，false 表示未退款（之後可重新執行）。")
    public EcpayRefundService.RefundResult resolve(@PathVariable UUID orderId, @Valid @RequestBody ResolveRequest request) {
        return service.resolve(orderId, request.refunded());
    }
}
