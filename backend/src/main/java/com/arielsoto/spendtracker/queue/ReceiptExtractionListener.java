package com.arielsoto.spendtracker.queue;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import com.arielsoto.spendtracker.receipt.ReceiptProcessingService;

import io.awspring.cloud.sqs.annotation.SqsListener;
import io.awspring.cloud.sqs.listener.SqsHeaders;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@ConditionalOnProperty(prefix = "app.sqs", name = "polling-enabled", havingValue = "true")
public class ReceiptExtractionListener {
    private static final String NAME = "receipt-extraction";

    private final ReceiptProcessingService receiptProcessingService;
    private final int maxReceiveCount;

    public ReceiptExtractionListener(
        SqsProperties sqsProperties,
        ReceiptProcessingService receiptProcessingService
    ) {
        this.receiptProcessingService = receiptProcessingService;
        this.maxReceiveCount = sqsProperties.maxReceiveCount();
    }

    @SqsListener(
        id = "receipt-extraction",
        value = "${app.sqs.receipt-extraction-queue-url}",
        maxConcurrentMessages = "1",
        maxMessagesPerPoll = "1",
        pollTimeoutSeconds = "20"
    )
    public void onMessage(
        String body,
        @Header(SqsHeaders.SQS_RAW_MESSAGE_ID_HEADER) String messageId,
        @Header(SqsHeaders.MessageSystemAttributes.SQS_APPROXIMATE_RECEIVE_COUNT) int receiveCount
    ) {
        SpendMessage spendMessage;

        try {
            spendMessage = SpendMessage.parse(body);
        } catch (IllegalArgumentException e) {
            log.warn("sqs_message_malformed name={} messageId={}", NAME, messageId);
            return;
        }

        receiptProcessingService.processExtraction(spendMessage.spendId(), receiveCount >= this.maxReceiveCount);
    }
}
