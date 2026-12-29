package com.anish.e_commerce.config;

import java.sql.SQLException;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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

    static final Duration DEFAULT_BUDGET = Duration.ofSeconds(15);
    static final int MAX_DUPLICATE_KEY_ATTEMPTS = 5;
    private static final long BASE_DELAY_MS = 10;
    private static final long MAX_DELAY_MS = 500;

    /** Serialization failure and deadlock. */
    private static final Set<String> CONFLICT_STATES = Set.of("40001", "40P01");

    /**
     * Unique violation: a copy of the same request won, which the next attempt finds
     * by looking it up. If it does not, trying for longer will not help.
     */
    private static final Set<String> DUPLICATE_KEY_STATES = Set.of("23505");

    private final TransactionTemplate transaction;
    private final Duration budget;

    /**
     * @param budget how long to keep trying. On a product many people buy at once only
     *     one order commits at a time, so the wait depends on the queue, not on a count.
     *     Must stay below the time limit of whatever is calling.
     */
    @Autowired
    public TransactionRetrier(
        PlatformTransactionManager transactionManager,
        @Value("${app.transaction.retry-budget:15s}") Duration budget
    ) {
        this.transaction = new TransactionTemplate(transactionManager);
        this.budget = budget;
    }

    public TransactionRetrier(PlatformTransactionManager transactionManager) {
        this(transactionManager, DEFAULT_BUDGET);
    }

    public <T> T call(Supplier<T> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            // The outer transaction is already doomed after a clash, so a retry
            // in here could never succeed.
            throw new IllegalStateException("Cannot retry inside another transaction");
        }
        long deadline = System.nanoTime() + budget.toNanos();
        for (int attempt = 1; ; attempt++) {
            try {
                return transaction.execute(status -> work.get());
            } catch (RuntimeException e) {
                boolean duplicateKey = hasState(e, DUPLICATE_KEY_STATES);
                if (!duplicateKey && !isConflict(e)) throw e;
                if (
                    System.nanoTime() - deadline >= 0 ||
                    (duplicateKey && attempt >= MAX_DUPLICATE_KEY_ATTEMPTS)
                ) {
                    throw new ConcurrencyFailureException(
                        "Gave up after " + attempt + " conflicting attempts",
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
        }
        return hasState(error, CONFLICT_STATES);
    }

    private static boolean hasState(Throwable error, Set<String> states) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && states.contains(sql.getSQLState())) return true;
        }
        return false;
    }

    /** Random, growing wait, so clashing requests do not clash again in step. */
    private static void pause(int attempt) {
        long ceiling = Math.min(MAX_DELAY_MS, BASE_DELAY_MS << Math.min(attempt, 10));
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(1, ceiling + 1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConcurrencyFailureException("Interrupted while retrying", e);
        }
    }
}
