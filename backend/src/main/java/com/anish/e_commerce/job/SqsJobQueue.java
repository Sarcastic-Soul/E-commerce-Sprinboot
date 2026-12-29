package com.anish.e_commerce.job;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.scheduler.model.ActionAfterCompletion;
import software.amazon.awssdk.services.scheduler.model.ConflictException;
import software.amazon.awssdk.services.scheduler.model.FlexibleTimeWindowMode;
import software.amazon.awssdk.services.sqs.SqsClient;
import tools.jackson.databind.ObjectMapper;

/** On AWS: jobs go to SQS, later ones through a one-time EventBridge schedule. */
@Component
@ConditionalOnExpression("!'${app.aws.job-queue-url:}'.isEmpty()")
@Slf4j
public class SqsJobQueue implements JobQueue {

    private static final DateTimeFormatter AT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss").withZone(ZoneOffset.UTC);

    private final SqsClient sqs;
    private final SchedulerClient scheduler;
    private final ObjectMapper json;
    private final String queueUrl;
    private final String queueArn;
    private final String scheduleGroup;
    private final String scheduleRoleArn;

    public SqsJobQueue(
        SqsClient sqs,
        SchedulerClient scheduler,
        ObjectMapper json,
        @Value("${app.aws.job-queue-url}") String queueUrl,
        @Value("${app.aws.job-queue-arn}") String queueArn,
        @Value("${app.aws.schedule-group}") String scheduleGroup,
        @Value("${app.aws.schedule-role-arn}") String scheduleRoleArn
    ) {
        this.sqs = sqs;
        this.scheduler = scheduler;
        this.json = json;
        this.queueUrl = queueUrl;
        this.queueArn = queueArn;
        this.scheduleGroup = scheduleGroup;
        this.scheduleRoleArn = scheduleRoleArn;
    }

    @Override
    public void send(Job job) {
        sqs.sendMessage(r -> r.queueUrl(queueUrl).messageBody(json.writeValueAsString(job)));
    }

    @Override
    public void sendAt(Job job, Instant time) {
        try {
            scheduler.createSchedule(r -> r
                // The same order always gets the same name, so a repeat adds nothing.
                .name(job.type() + "-" + job.orderId())
                .groupName(scheduleGroup)
                .scheduleExpression("at(" + AT.format(time.truncatedTo(ChronoUnit.SECONDS)) + ")")
                .flexibleTimeWindow(w -> w.mode(FlexibleTimeWindowMode.OFF))
                .actionAfterCompletion(ActionAfterCompletion.DELETE)
                .target(t -> t
                    .arn(queueArn)
                    .roleArn(scheduleRoleArn)
                    .input(json.writeValueAsString(job))
                )
            );
        } catch (ConflictException e) {
            log.debug("Already scheduled: {}", job);
        } catch (RuntimeException e) {
            log.warn("Could not schedule {}; housekeeping will do it: {}", job, e.getMessage());
        }
    }
}
