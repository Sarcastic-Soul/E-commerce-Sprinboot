package com.anish.e_commerce.controller;

import com.anish.e_commerce.config.DemoAccountGuard;
import com.anish.e_commerce.dto.OrderResponse;
import com.anish.e_commerce.dto.PlaceOrderRequest;
import com.anish.e_commerce.exception.BusinessException;
import com.anish.e_commerce.service.OrderExpiryJob;
import com.anish.e_commerce.service.OrderService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderController {

    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9_-]{8,64}");

    private final OrderService orderService;
    private final OrderExpiryJob orderExpiryJob;
    private final DemoAccountGuard demoAccounts;

    /**
     * The client makes up one Idempotency-Key per checkout and sends the same one if
     * it has to repeat the request; it then gets the same order back.
     */
    @PostMapping("/place")
    public ResponseEntity<OrderResponse> placeOrder(
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @Valid @RequestBody PlaceOrderRequest request,
        Authentication authentication
    ) {
        if (!IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
            throw new BusinessException(
                "Idempotency-Key must be 8 to 64 letters, digits, dashes or underscores"
            );
        }
        // Release stock held by abandoned checkouts first, so it can be bought
        // again. Done here, outside placeOrder's transaction, so each expiry
        // commits on its own.
        orderExpiryJob.sweepIfDue();
        return ResponseEntity.ok(
            orderService.placeOrder(authentication.getName(), request, idempotencyKey)
        );
    }

    @GetMapping("/history")
    public ResponseEntity<List<OrderResponse>> getOrderHistory(
        Authentication authentication
    ) {
        return ResponseEntity.ok(
            orderService.getUserOrders(authentication.getName())
        );
    }

    @GetMapping("/{id}")
    public ResponseEntity<OrderResponse> getOrder(
        @PathVariable Long id,
        Authentication authentication
    ) {
        return ResponseEntity.ok(
            demoAccounts.visibleTo(
                authentication,
                orderService.getOrder(id, authentication.getName(), isAdmin(authentication))
            )
        );
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<OrderResponse> cancelOrder(
        @PathVariable Long id,
        Authentication authentication
    ) {
        return ResponseEntity.ok(
            orderService.cancelOrder(id, authentication.getName())
        );
    }

    static boolean isAdmin(Authentication authentication) {
        return authentication != null && authentication
            .getAuthorities()
            .stream()
            .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }
}
