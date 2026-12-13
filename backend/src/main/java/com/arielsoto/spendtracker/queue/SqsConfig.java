package com.arielsoto.spendtracker.queue;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.awspring.cloud.sqs.operations.SqsTemplate;

@Configuration
@EnableConfigurationProperties(SqsProperties.class)
class SqsConfig {

    // The SqsTemplate exists only while Spring Cloud AWS's SQS support is on (the same property and
    // default as the library's). Tests turn it off and use TestQueueConfig's publisher instead.
    @Bean
    @ConditionalOnProperty(name = "spring.cloud.aws.sqs.enabled", havingValue = "true", matchIfMissing = true)
    ReceiptQueuePublisher receiptQueuePublisher(SqsTemplate sqsTemplate, SqsProperties properties) {
        return new SqsReceiptQueuePublisher(sqsTemplate, properties);
    }
}
