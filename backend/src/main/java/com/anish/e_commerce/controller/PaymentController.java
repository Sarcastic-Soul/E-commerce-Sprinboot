package com.anish.e_commerce.controller;

import com.anish.e_commerce.exception.BusinessException;
import com.anish.e_commerce.service.OrderService;
import com.anish.e_commerce.service.PaymentService;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;
    private final OrderService orderService;

    // The key ID is public (Razorpay's checkout script needs it in the browser),
    // so the frontend asks for it here instead of having it baked in at build
    // time. Rotating keys then only means changing the backend's env vars.
    @Value("${razorpay.key.id}")
    private String razorpayKeyId;

    @GetMapping("/config")
    public Map<String, String> paymentConfig() {
        return Map.of("keyId", razorpayKeyId);
    }

    @PostMapping("/verify")
    public ResponseEntity<Map<String, String>> verifyPayment(
        @RequestBody Map<String, String> payload,
        Authentication authentication
    ) {
        String razorpayOrderId = payload.get("razorpay_order_id");
        String razorpayPaymentId = payload.get("razorpay_payment_id");
        String razorpaySignature = payload.get("razorpay_signature");

        if (
            razorpayOrderId == null ||
            razorpayPaymentId == null ||
            razorpaySignature == null ||
            !paymentService.verifySignature(razorpayOrderId, razorpayPaymentId, razorpaySignature)
        ) {
            throw new BusinessException("Payment signature verification failed.");
        }

        // Failures keep their own status (403, 404, 409 ...) from GlobalExceptionHandler,
        // so the browser can tell "try again" apart from "this will never work".
        orderService.processSuccessfulPayment(
            razorpayOrderId,
            razorpayPaymentId,
            authentication.getName()
        );
        return ResponseEntity.ok(
            Map.of("status", "success", "message", "Payment verified and order completed.")
        );
    }

    @PostMapping("/fail")
    public ResponseEntity<Map<String, String>> failPayment(
        @RequestBody Map<String, String> payload,
        Authentication authentication
    ) {
        String razorpayOrderId = payload.get("razorpay_order_id");

        if (razorpayOrderId == null || razorpayOrderId.isEmpty()) {
            throw new BusinessException("Razorpay Order ID is required");
        }

        orderService.processFailedPayment(razorpayOrderId, authentication.getName());
        return ResponseEntity.ok(
            Map.of("status", "success", "message", "Payment failed. Order marked as rejected.")
        );
    }
}
