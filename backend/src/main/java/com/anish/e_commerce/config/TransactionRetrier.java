package com.anish.e_commerce.config;

import java.sql.SQLException;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs work in a transaction and, if another transaction got there first, runs it
 * again from the start so it sees what the winner did.
 *
 * PostgreSQL reports most clashes through @Version; Aurora DSQL has no row locks and
 * reports them at commit as SQLSTATE 40001. Both end up here, so callers only have
 * to make their work safe to repeat: database writes only, no calls to Razorpay.
 */
@Component
public class TransactionRetrier {

    static final int MAX_ATTEMPTS = 10;
    private static final long BASE_DELAY_MS = 10;
    private static final long MAX_DELAY_MS = 500;

    /**
     * Serialization failure, deadlock, and unique violation. The last one means a
     * copy of the same request won, which the next attempt finds by looking it up.
     */
    private static final Set<String> RETRYABLE_STATES = Set.of("40001", "40P01", "23505");

    private final TransactionTemplate transaction;

    public TransactionRetrier(PlatformTransactionManager transactionManager) {
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public <T> T call(Supplier<T> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            // The outer transaction is already doomed after a clash, so a retry
            // in here could never succeed.
            throw new IllegalStateException("Cannot retry inside another transaction");
        }
        for (int attempt = 1; ; attempt++) {
            try {
                return transaction.execute(status -> work.get());
            } catch (RuntimeException e) {
                if (!isConflict(e)) throw e;
                if (attempt == MAX_ATTEMPTS) {
                    throw new ConcurrencyFailureException(
                        "Gave up after " + MAX_ATTEMPTS + " conflicting attempts",
                        e
                    );
                }
                pause(attempt);
            }
        }
    }

    static boolean isConflict(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof ConcurrencyFailureException) return true;
            if (t instanceof SQLException sql && RETRYABLE_STATES.contains(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    /** Random, growing wait, so clashing requests do not clash again in step. */
    private static void pause(int attempt) {
        long ceiling = Math.min(MAX_DELAY_MS, BASE_DELAY_MS << attempt);
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(1, ceiling + 1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConcurrencyFailureException("Interrupted while retrying", e);
        }
    }
}
