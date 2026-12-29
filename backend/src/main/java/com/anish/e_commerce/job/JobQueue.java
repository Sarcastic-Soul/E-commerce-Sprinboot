package com.anish.e_commerce.job;

import java.time.Instant;

/** Hands work to whatever runs it: this process, or SQS and a second Lambda. */
public interface JobQueue {
    /** Throws if the job could not be handed over. */
    void send(Job job);

    /**
     * Runs the job at a later time. Best effort: anything sent here must also be
     * found by the housekeeping job.
     */
    void sendAt(Job job, Instant time);
}
