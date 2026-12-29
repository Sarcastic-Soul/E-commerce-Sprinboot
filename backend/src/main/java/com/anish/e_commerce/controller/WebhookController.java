package com.anish.e_commerce.controller;

import com.anish.e_commerce.job.Job;
import com.anish.e_commerce.job.JobQueue;
import com.anish.e_commerce.service.PaymentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Razorpay tells us about payments here, so an order completes even when the buyer
 * closes the browser right after paying. Only the signature is checked and the ids
 * queued; an error answer makes Razorpay send the event again.
 */
@RestController
@RequestMapping("/api/webhooks")
@RequiredArgsConstructor
@Slf4j
public class WebhookController {

    private final PaymentService paymentService;
    private final JobQueue jobs;
    private final ObjectMapper json;

    @PostMapping("/razorpay")
    public ResponseEntity<Void> razorpay(
        // The signature covers the exact bytes sent, so take the body unparsed.
        @RequestBody byte[] body,
        @RequestHeader(value = "X-Razorpay-Signature", required = false) String signature
    ) {
        if (!paymentService.isFromRazorpay(body, signature)) {
            return ResponseEntity.status(401).build();
        }
        JsonNode event;
        try {
            event = json.readTree(body);
        } catch (JacksonException e) {
            return ResponseEntity.badRequest().build();
        }
        // A declined card (payment.failed) is not the end: the buyer can try another
        // one until the order expires. Money only moves with these two.
        String name = event.path("event").asString("");
        if (name.equals("payment.captured") || name.equals("order.paid")) {
            JsonNode payment = event.path("payload").path("payment").path("entity");
            String orderId = payment.path("order_id").asString("");
            String paymentId = payment.path("id").asString("");
            if (orderId.isEmpty() || paymentId.isEmpty()) {
                log.warn("Ignored a {} event without an order", name);
            } else {
                jobs.send(Job.payment(orderId, paymentId));
            }
        }
        return ResponseEntity.ok().build();
    }
}
