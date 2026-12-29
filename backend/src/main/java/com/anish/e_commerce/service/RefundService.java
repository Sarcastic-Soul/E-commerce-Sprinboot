package com.anish.e_commerce.service;

import com.anish.e_commerce.config.TransactionRetrier;
import com.anish.e_commerce.model.Order;
import com.anish.e_commerce.model.Refund;
import com.anish.e_commerce.model.Refund.RefundStatus;
import com.anish.e_commerce.repo.RefundRepo;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pays buyers back, and keeps trying until Razorpay accepts. {@link #request} saves
 * what is owed together with the order change; {@link #attempt} does the slow call
 * to Razorpay afterwards, outside any transaction.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RefundService {

    private static final Duration FIRST_RETRY = Duration.ofMinutes(1);
    private static final Duration LONGEST_RETRY = Duration.ofHours(6);
    private static final int LOUD_AFTER_ATTEMPTS = 5;

    private final RefundRepo refundRepo;
    private final PaymentService paymentService;
    private final TransactionRetrier transactions;

    /**
     * Records that the whole order amount is owed back for this payment. Asking
     * twice for the same payment changes nothing.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void request(Order order, String paymentId) {
        if (refundRepo.findByRazorpayPaymentId(paymentId).isPresent()) return;

        Instant now = Instant.now();
        Refund refund = new Refund();
        refund.setOrder(order);
        refund.setRazorpayPaymentId(paymentId);
        refund.setAmount(order.getTotalAmount());
        refund.setCreatedAt(now);
        refund.setNextAttemptAt(now);
        refundRepo.save(refund);
    }

    /**
     * Tries one refund now. Never throws: whatever goes wrong, the saved row is
     * picked up again by {@link #retryDue}. Returns true once the money is on its way.
     */
    public boolean attempt(String paymentId) {
        try {
            BigDecimal amount = transactions.call(() -> claim(paymentId));
            if (amount == null || !paymentService.refund(paymentId, amount)) {
                return false;
            }
            transactions.call(() -> markDone(paymentId));
            return true;
        } catch (RuntimeException e) {
            log.warn("Refund attempt for payment {} did not finish: {}", paymentId, e.getMessage());
            return false;
        }
    }

    /** Retries every refund that is due; returns how many went through. */
    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT1M")
    public int retryDue() {
        List<String> due = refundRepo
            .findTop50ByStatusAndNextAttemptAtLessThanEqualOrderByNextAttemptAt(
                RefundStatus.PENDING,
                Instant.now()
            )
            .stream()
            .map(Refund::getRazorpayPaymentId)
            .toList();
        int done = 0;
        for (String paymentId : due) {
            if (attempt(paymentId)) done++;
        }
        return done;
    }

    /**
     * Takes this attempt by moving the next one into the future, so a second worker
     * finds nothing to do, and a crash halfway just waits for that next attempt.
     */
    private BigDecimal claim(String paymentId) {
        Instant now = Instant.now();
        Refund refund = refundRepo.findByRazorpayPaymentId(paymentId).orElse(null);
        if (
            refund == null ||
            refund.getStatus() != RefundStatus.PENDING ||
            refund.getNextAttemptAt().isAfter(now)
        ) {
            return null;
        }
        refund.setAttempts(refund.getAttempts() + 1);
        refund.setNextAttemptAt(now.plus(delayAfter(refund.getAttempts())));
        refundRepo.save(refund);
        if (refund.getAttempts() >= LOUD_AFTER_ATTEMPTS) {
            log.error("Refund for payment {} is on attempt {}", paymentId, refund.getAttempts());
        }
        return refund.getAmount();
    }

    private Void markDone(String paymentId) {
        refundRepo.findByRazorpayPaymentId(paymentId).ifPresent(refund -> {
            refund.setStatus(RefundStatus.DONE);
            refund.setCompletedAt(Instant.now());
            refundRepo.save(refund);
        });
        return null;
    }

    /** 1 min, 2 min, 4 min ... up to 6 hours. */
    static Duration delayAfter(int attempts) {
        Duration delay = FIRST_RETRY.multipliedBy(1L << Math.min(attempts - 1, 10));
        return delay.compareTo(LONGEST_RETRY) > 0 ? LONGEST_RETRY : delay;
    }
}
