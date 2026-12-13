package com.arielsoto.spendtracker.queue;

import java.util.UUID;

import io.awspring.cloud.sqs.operations.SqsTemplate;

/**
 * Publishes to the receipt queues through Spring Cloud AWS's SqsTemplate (ADR 0008).
 */
public class SqsReceiptQueuePublisher implements ReceiptQueuePublisher {

    private final SqsTemplate sqsTemplate;
    private final String extractionQueueUrl;
    private final String enrichmentQueueUrl;

    public SqsReceiptQueuePublisher(SqsTemplate sqsTemplate, SqsProperties properties) {
        this.sqsTemplate = sqsTemplate;
        this.extractionQueueUrl = properties.receiptExtractionQueueUrl();
        this.enrichmentQueueUrl = properties.spendEnrichmentQueueUrl();
    }

    @Override
    public void publishForExtraction(UUID spendId) {
        send(extractionQueueUrl, spendId);
    }

    @Override
    public void publishForEnrichment(UUID spendId) {
        send(enrichmentQueueUrl, spendId);
    }

    // The body is the Spend id as plain text, which the listeners parse. The template would send a UUID
    // payload as JSON, in quotes. Given a URL, it sends without looking the queue up by name.
    private void send(String queueUrl, UUID spendId) {
        sqsTemplate.send(queueUrl, spendId.toString());
    }
}
