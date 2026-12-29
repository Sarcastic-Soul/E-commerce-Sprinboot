package com.anish.e_commerce.service;

import com.razorpay.Order;
import com.razorpay.RazorpayClient;
import com.razorpay.RazorpayException;
import com.razorpay.Utils;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

@Service
@Slf4j
public class PaymentService {

    private final RazorpayClient razorpayClient;
    private final String keySecret;
    private final String webhookSecret;

    public PaymentService(
            @Value("${razorpay.key.id}") String keyId,
            @Value("${razorpay.key.secret}") String keySecret,
            @Value("${razorpay.webhook.secret:}") String webhookSecret) throws RazorpayException {
        this.razorpayClient = new RazorpayClient(keyId, keySecret);
        this.keySecret = keySecret;
        this.webhookSecret = webhookSecret;
    }

    public String createRazorpayOrder(BigDecimal amount, String receiptId) throws RazorpayException {
        JSONObject orderRequest = new JSONObject();
        int amountInSubunits = toSubunits(amount);
        orderRequest.put("amount", amountInSubunits);
        orderRequest.put("currency", "INR");
        orderRequest.put("receipt", receiptId);

        Order order = razorpayClient.orders.create(orderRequest);
        return order.get("id");
    }

    /**
     * Gives the money back; safe to call again for the same payment. Asks Razorpay
     * first what was already refunded, because an earlier call may have worked even
     * though we never saw its answer. A failure is logged and reported as false,
     * never thrown: RefundService tries again later.
     */
    public boolean refund(String paymentId, BigDecimal amount) {
        try {
            int subunits = toSubunits(amount);
            Object refunded = razorpayClient.payments.fetch(paymentId).get("amount_refunded");
            if (refunded instanceof Number n && n.intValue() >= subunits) {
                return true;
            }
            JSONObject request = new JSONObject();
            request.put("amount", subunits);
            razorpayClient.payments.refund(paymentId, request);
            log.info("Refunded payment {} ({})", paymentId, amount);
            return true;
        } catch (Exception e) {
            log.warn("Refund failed for payment {}: {}", paymentId, e.getMessage());
            return false;
        }
    }

    // Razorpay expects the amount in subunits (paise for INR). Rounded, not
    // truncated, so 179.985 never silently loses a paisa.
    private static int toSubunits(BigDecimal amount) {
        return amount
            .multiply(new BigDecimal("100"))
            .setScale(0, RoundingMode.HALF_UP)
            .intValueExact();
    }

    /** Checks a webhook's signature. With no secret set, nothing is accepted. */
    public boolean isFromRazorpay(byte[] body, String signature) {
        if (webhookSecret.isBlank() || signature == null) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = HexFormat.of().formatHex(mac.doFinal(body));
            return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signature.getBytes(StandardCharsets.UTF_8)
            );
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public boolean verifySignature(String orderId, String paymentId, String signature) {
        try {
            JSONObject options = new JSONObject();
            options.put("razorpay_order_id", orderId);
            options.put("razorpay_payment_id", paymentId);
            options.put("razorpay_signature", signature);

            return Utils.verifyPaymentSignature(options, keySecret);
        } catch (RazorpayException e) {
            return false;
        }
    }
}
