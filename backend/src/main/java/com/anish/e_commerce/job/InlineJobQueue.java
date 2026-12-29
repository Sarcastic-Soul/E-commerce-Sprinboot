package com.anish.e_commerce.job;

import java.time.Instant;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/**
 * For one long-running server: jobs run straight away in the calling thread, and
 * the timers in the services take care of the later ones.
 */
@Component
@ConditionalOnExpression("'${app.aws.job-queue-url:}'.isEmpty()")
public class InlineJobQueue implements JobQueue {

    // Lazy: the runner needs the services, and the services need this queue.
    private final ObjectProvider<JobRunner> runner;

    public InlineJobQueue(ObjectProvider<JobRunner> runner) {
        this.runner = runner;
    }

    @Override
    public void send(Job job) {
        runner.getObject().run(job);
    }

    @Override
    public void sendAt(Job job, Instant time) {}
}
