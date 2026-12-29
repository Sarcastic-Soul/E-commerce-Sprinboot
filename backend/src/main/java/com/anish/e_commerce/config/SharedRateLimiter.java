package com.anish.e_commerce.config;

import java.time.Clock;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Counts requests per key and minute in the database, so all instances share one
 * count. One upsert per request: it needs no row lock, which Aurora DSQL lacks.
 */
@Component
@Slf4j
public class SharedRateLimiter {

    private static final long WINDOW_SECONDS = 60;
    private static final int DELETE_BATCH = 500;

    private static final String COUNT = """
        insert into rate_limit (id, window_start, hits) values (?, ?, 1)
        on conflict (id) do update set
            hits = case
                when rate_limit.window_start = excluded.window_start then rate_limit.hits + 1
                else 1
            end,
            window_start = excluded.window_start
        returning hits
        """;

    private final JdbcTemplate jdbc;
    private final TransactionRetrier transactions;
    private final Clock clock;

    @Autowired
    public SharedRateLimiter(JdbcTemplate jdbc, TransactionRetrier transactions) {
        this(jdbc, transactions, Clock.systemUTC());
    }

    SharedRateLimiter(JdbcTemplate jdbc, TransactionRetrier transactions, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.clock = clock;
    }

    /** Counts this request; true if it is still within the limit for this minute. */
    public boolean allow(String key, int limit) {
        try {
            Integer hits = transactions.call(() ->
                jdbc.queryForObject(COUNT, Integer.class, key, windowStart())
            );
            return hits != null && hits <= limit;
        } catch (ConcurrencyFailureException e) {
            return false; // So many at once on one key can only be an attack.
        } catch (RuntimeException e) {
            // A limiter must not take login down with it. If the database is really
            // gone, login fails by itself.
            log.warn("Shared rate limit check skipped: {}", e.getMessage());
            return true;
        }
    }

    /** Deletes counters of past minutes; returns how many. */
    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT10M")
    public int deleteOld() {
        int total = 0;
        int deleted;
        do {
            // In small steps: DSQL limits how many rows one transaction may change.
            deleted = transactions.call(() -> jdbc.update(
                "delete from rate_limit where id in " +
                    "(select id from rate_limit where window_start < ? limit " + DELETE_BATCH + ")",
                windowStart()
            ));
            total += deleted;
        } while (deleted == DELETE_BATCH);
        return total;
    }

    private long windowStart() {
        long now = clock.instant().getEpochSecond();
        return now - (now % WINDOW_SECONDS);
    }
}
