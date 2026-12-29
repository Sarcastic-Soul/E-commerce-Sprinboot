package com.anish.e_commerce.job;

import com.anish.e_commerce.config.SharedRateLimiter;
import com.anish.e_commerce.exception.ResourceNotFoundException;
import com.anish.e_commerce.service.OrderExpiryJob;
import com.anish.e_commerce.service.OrderService;
import com.anish.e_commerce.service.RefreshTokenService;
import com.anish.e_commerce.service.RefundService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Does one job. The queue may deliver a job twice, late or out of order, so every
 * branch looks at the current state first and can be repeated. Throwing means
 * "try again later".
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class JobRunner {

    private final OrderService orderService;
    private final OrderExpiryJob orderExpiryJob;
    private final RefundService refundService;
    private final RefreshTokenService refreshTokenService;
    private final SharedRateLimiter rateLimiter;

    public void run(Job job) {
        switch (job.type()) {
            case PAYMENT -> recordPayment(job);
            case REFUND -> refundService.attempt(job.paymentId());
            case EXPIRE_ORDER -> orderService.expireOrder(job.orderId());
            case HOUSEKEEPING -> housekeeping();
        }
    }

    private void recordPayment(Job job) {
        try {
            orderService.confirmPayment(job.razorpayOrderId(), job.paymentId());
        } catch (ResourceNotFoundException e) {
            // Not from this shop: a Razorpay account can serve several.
            log.warn("Payment {} is for an order we do not have", job.paymentId());
        }
    }

    private void housekeeping() {
        log.info(
            "Housekeeping: {} orders expired, {} refunds sent, {} sessions and {} rate limits deleted",
            orderExpiryJob.sweep(),
            refundService.retryDue(),
            refreshTokenService.deleteExpired(),
            rateLimiter.deleteOld()
        );
    }
}
