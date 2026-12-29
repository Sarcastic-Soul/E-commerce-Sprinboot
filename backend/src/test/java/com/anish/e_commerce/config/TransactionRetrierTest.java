package com.anish.e_commerce.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.transaction.PlatformTransactionManager;

class TransactionRetrierTest {

    private final TransactionRetrier retrier = new TransactionRetrier(
        mock(PlatformTransactionManager.class)
    );

    /** How Aurora DSQL reports a clash, wrapped by whatever layers are above it. */
    private static RuntimeException conflict() {
        return new RuntimeException(new SQLException("change conflicts (OC000)", "40001"));
    }

    @Test
    void runsAgainAfterAConflict() {
        AtomicInteger runs = new AtomicInteger();
        assertEquals("done", retrier.call(() -> {
            if (runs.incrementAndGet() < 3) throw conflict();
            return "done";
        }));
        assertEquals(3, runs.get());
    }

    @Test
    void doesNotRepeatOtherErrors() {
        AtomicInteger runs = new AtomicInteger();
        assertThrows(IllegalArgumentException.class, () -> retrier.call(() -> {
            runs.incrementAndGet();
            throw new IllegalArgumentException("bad input");
        }));
        assertEquals(1, runs.get());
    }

    @Test
    void givesUpWithAConflictErrorWhenTimeIsUp() {
        TransactionRetrier impatient = new TransactionRetrier(
            mock(PlatformTransactionManager.class),
            Duration.ofMillis(100)
        );
        AtomicInteger runs = new AtomicInteger();
        assertThrows(ConcurrencyFailureException.class, () -> impatient.call(() -> {
            runs.incrementAndGet();
            throw conflict();
        }));
        assertTrue(runs.get() > 1);
    }

    @Test
    void stopsEarlyWhenADuplicateKeyNeverResolves() {
        AtomicInteger runs = new AtomicInteger();
        assertThrows(ConcurrencyFailureException.class, () -> retrier.call(() -> {
            runs.incrementAndGet();
            throw new RuntimeException(new SQLException("duplicate key", "23505"));
        }));
        assertEquals(TransactionRetrier.MAX_DUPLICATE_KEY_ATTEMPTS, runs.get());
    }
}
