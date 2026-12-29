package com.anish.e_commerce.service;

import com.razorpay.RazorpayException;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

/**
 * Stands in for Razorpay in a load test, so that thousands of orders do not hit their
 * servers. Only load/up.sh adds it to a package; it is never part of a normal build.
 * Signatures and webhooks still go through the real code.
 */
@Primary
@Service
public class LoadTestPayments extends PaymentService {

    public LoadTestPayments(
            @Value("${razorpay.key.id}") String keyId,
            @Value("${razorpay.key.secret}") String keySecret,
            @Value("${razorpay.webhook.secret:}") String webhookSecret) throws RazorpayException {
        super(keyId, keySecret, webhookSecret);
    }

    @Override
    public String createRazorpayOrder(BigDecimal amount, String receiptId) {
        try {
            Thread.sleep(150); // about what the real call takes
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return "order_load_" + UUID.randomUUID().toString().replace("-", "");
    }

    @Override
    public boolean refund(String paymentId, BigDecimal amount) {
        return true;
    }
}
