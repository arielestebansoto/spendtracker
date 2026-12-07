package com.arielsoto.spendtracker.queue;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;

@Configuration
@EnableConfigurationProperties(SqsProperties.class)
class SqsConfig {

    @Bean
    SqsClient sqsClient(SqsProperties properties) {
        return SqsClient.builder()
            .region(Region.of(properties.region()))
            .build();
    }

    @Bean
    ReceiptQueuePublisher receiptQueuePublisher(SqsClient sqsClient, SqsProperties properties) {
        return new SqsReceiptQueuePublisher(sqsClient, properties);
    }
}
