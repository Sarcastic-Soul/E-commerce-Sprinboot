package com.anish.e_commerce.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.sqs.SqsClient;

/** Region and credentials come from the environment. Lazy: a local run needs neither. */
@Configuration
@Lazy
public class AwsConfig {

    @Bean
    public S3Client s3() {
        return S3Client.create();
    }

    @Bean
    public SqsClient sqs() {
        return SqsClient.create();
    }

    @Bean
    public SchedulerClient scheduler() {
        return SchedulerClient.create();
    }
}
