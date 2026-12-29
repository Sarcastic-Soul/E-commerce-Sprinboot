package com.anish.e_commerce.lambda;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse.BatchItemFailure;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import com.anish.e_commerce.job.Job;
import com.anish.e_commerce.job.JobRunner;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * Runs the queued jobs. Only the failed ones of a batch go back to the queue, and
 * after a few tries to the dead-letter queue, which raises an alarm.
 */
@Slf4j
public class WorkerHandler implements RequestHandler<SQSEvent, SQSBatchResponse> {

    private final JobRunner runner;
    private final ObjectMapper json;

    public WorkerHandler() {
        this(
            LambdaApp.context().getBean(JobRunner.class),
            LambdaApp.context().getBean(ObjectMapper.class)
        );
    }

    WorkerHandler(JobRunner runner, ObjectMapper json) {
        this.runner = runner;
        this.json = json;
    }

    @Override
    public SQSBatchResponse handleRequest(SQSEvent event, Context context) {
        List<BatchItemFailure> failures = new ArrayList<>();
        for (SQSEvent.SQSMessage message : event.getRecords()) {
            try {
                runner.run(json.readValue(message.getBody(), Job.class));
            } catch (RuntimeException e) {
                log.error("Job {} failed", message.getBody(), e);
                failures.add(new BatchItemFailure(message.getMessageId()));
            }
        }
        return new SQSBatchResponse(failures);
    }
}
