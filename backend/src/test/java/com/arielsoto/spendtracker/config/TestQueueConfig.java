package com.arielsoto.spendtracker.config;

import org.mockito.Mockito;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import com.arielsoto.spendtracker.queue.ReceiptQueuePublisher;

// Tests turn Spring Cloud AWS's SQS support off (spring.cloud.aws.sqs.enabled: false), so there is no
// SqsTemplate and SqsConfig creates no publisher. This one sends nothing.
@Configuration
@Profile("test")
public class TestQueueConfig {

    @Bean
    public ReceiptQueuePublisher receiptQueuePublisher() {
        return Mockito.mock(ReceiptQueuePublisher.class);
    }
}
