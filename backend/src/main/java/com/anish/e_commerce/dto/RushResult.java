package com.anish.e_commerce.dto;

import java.time.Instant;
import java.util.List;

/**
 * What came out of one run of the Rush demo.
 *
 * @param won paid orders, counted in the database after the run
 * @param failed buyers who got no clear answer in time
 * @param oversold paid orders beyond the units there were; must be 0
 * @param stockLeft units left, read from the database after the run
 * @param answers one per buyer, in the order they were answered
 */
public record RushResult(
    long id,
    Instant startedAt,
    int buyers,
    int units,
    int won,
    int refused,
    int failed,
    int oversold,
    int stockLeft,
    long durationMs,
    List<Answer> answers
) {
    /** @param ms from the start of the run until this buyer had an answer */
    public record Answer(int buyer, Outcome outcome, long ms) {}

    public enum Outcome {
        WON,
        REFUSED,
        FAILED,
    }
}
