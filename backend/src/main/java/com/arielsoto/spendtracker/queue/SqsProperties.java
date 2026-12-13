package com.arielsoto.spendtracker.queue;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.sqs")
// The region comes from Spring Cloud AWS's client, through the AWS SDK default chain (AWS_REGION).
public record SqsProperties(
    String receiptExtractionQueueUrl,
    String spendEnrichmentQueueUrl,
    int maxReceiveCount,
    boolean pollingEnabled
) {}
