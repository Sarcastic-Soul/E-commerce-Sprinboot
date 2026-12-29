package com.anish.e_commerce.lambda;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import com.anish.e_commerce.job.Job;
import com.anish.e_commerce.job.JobRunner;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class WorkerHandlerTest {

    private final ObjectMapper json = new ObjectMapper();
    private final JobRunner runner = mock(JobRunner.class);
    private final WorkerHandler worker = new WorkerHandler(runner, json);

    private static SQSEvent.SQSMessage message(String id, String body) {
        SQSEvent.SQSMessage message = new SQSEvent.SQSMessage();
        message.setMessageId(id);
        message.setBody(body);
        return message;
    }

    @Test
    void onlyTheFailedJobsGoBackToTheQueue() {
        Job good = Job.payment("order_1", "pay_1");
        Job bad = Job.refund("pay_2");
        doThrow(new IllegalStateException("database is down")).when(runner).run(bad);
        SQSEvent event = new SQSEvent();
        event.setRecords(List.of(
            message("m1", json.writeValueAsString(bad)),
            message("m2", "not json"),
            message("m3", json.writeValueAsString(good)),
            // What the hourly schedule in the SAM template sends.
            message("m4", "{\"type\":\"HOUSEKEEPING\"}")
        ));

        SQSBatchResponse response = worker.handleRequest(event, null);

        assertThat(response.getBatchItemFailures())
            .extracting(SQSBatchResponse.BatchItemFailure::getItemIdentifier)
            .containsExactly("m1", "m2");
        verify(runner).run(good);
        verify(runner).run(Job.housekeeping());
    }
}
