package com.anish.e_commerce.job;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.anish.e_commerce.config.SharedRateLimiter;
import com.anish.e_commerce.exception.ResourceNotFoundException;
import com.anish.e_commerce.service.OrderExpiryJob;
import com.anish.e_commerce.service.OrderService;
import com.anish.e_commerce.service.RefreshTokenService;
import com.anish.e_commerce.service.RefundService;
import org.junit.jupiter.api.Test;

class JobRunnerTest {

    private final OrderService orders = mock(OrderService.class);
    private final OrderExpiryJob expiry = mock(OrderExpiryJob.class);
    private final RefundService refunds = mock(RefundService.class);
    private final RefreshTokenService sessions = mock(RefreshTokenService.class);
    private final SharedRateLimiter limits = mock(SharedRateLimiter.class);
    private final JobRunner runner = new JobRunner(orders, expiry, refunds, sessions, limits);

    @Test
    void sendsEachJobToItsService() {
        runner.run(Job.payment("order_1", "pay_1"));
        runner.run(Job.refund("pay_2"));
        runner.run(Job.expireOrder(7L));

        verify(orders).confirmPayment("order_1", "pay_1");
        verify(refunds).attempt("pay_2");
        verify(orders).expireOrder(7L);
    }

    @Test
    void housekeepingDoesEveryCleanup() {
        runner.run(Job.housekeeping());

        verify(expiry).sweep();
        verify(refunds).retryDue();
        verify(sessions).deleteExpired();
        verify(limits).deleteOld();
    }

    @Test
    void aPaymentForAnUnknownOrderIsDroppedButOtherErrorsAreRetried() {
        doThrow(new ResourceNotFoundException("no such order"))
            .when(orders).confirmPayment("order_other_shop", "pay_1");
        doThrow(new IllegalStateException("database is down"))
            .when(orders).confirmPayment("order_1", "pay_1");

        assertThatCode(() -> runner.run(Job.payment("order_other_shop", "pay_1")))
            .doesNotThrowAnyException();
        assertThatThrownBy(() -> runner.run(Job.payment("order_1", "pay_1")))
            .isInstanceOf(IllegalStateException.class);
    }
}
