package com.arielsoto.spendtracker.queue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.awspring.cloud.sqs.operations.SqsTemplate;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageResponse;

// A real SqsTemplate over a mocked SQS client, so the tests see the request that reaches SQS.
@ExtendWith(MockitoExtension.class)
class SqsReceiptQueuePublisherTest {

    private static final String EXTRACTION_URL = "https://sqs.us-east-1.amazonaws.com/123456789012/dev-receipt-extraction";
    private static final String ENRICHMENT_URL = "https://sqs.us-east-1.amazonaws.com/123456789012/dev-spend-enrichment";

    @Mock
    private SqsAsyncClient sqsAsyncClient;

    private SqsReceiptQueuePublisher publisher;

    @BeforeEach
    void setUp() {
        // SQS message ids are UUIDs, and the template parses the one it gets back.
        SendMessageResponse response = SendMessageResponse.builder().messageId(UUID.randomUUID().toString()).build();
        when(sqsAsyncClient.sendMessage(any(SendMessageRequest.class)))
            .thenReturn(CompletableFuture.completedFuture(response));
        SqsTemplate sqsTemplate = SqsTemplate.builder().sqsAsyncClient(sqsAsyncClient).build();
        publisher = new SqsReceiptQueuePublisher(
            sqsTemplate,
            new SqsProperties(EXTRACTION_URL, ENRICHMENT_URL, 3, true)
        );
    }

    // The listeners parse the body with UUID.fromString, so it must be the bare id, not JSON.
    @Test
    void publishForExtractionSendsTheSpendIdAsPlainTextToTheExtractionQueue() {
        UUID spendId = UUID.randomUUID();

        publisher.publishForExtraction(spendId);

        SendMessageRequest request = sentRequest();
        assertThat(request.queueUrl()).isEqualTo(EXTRACTION_URL);
        assertThat(request.messageBody()).isEqualTo(spendId.toString());
    }

    @Test
    void publishForEnrichmentSendsTheSpendIdAsPlainTextToTheEnrichmentQueue() {
        UUID spendId = UUID.randomUUID();

        publisher.publishForEnrichment(spendId);

        SendMessageRequest request = sentRequest();
        assertThat(request.queueUrl()).isEqualTo(ENRICHMENT_URL);
        assertThat(request.messageBody()).isEqualTo(spendId.toString());
    }

    // Given a URL, the template never looks the queue up by name, so it can never create one either
    // (its default when a lookup finds no queue).
    @Test
    void sendsWithoutLookingTheQueueUp() {
        publisher.publishForExtraction(UUID.randomUUID());

        verify(sqsAsyncClient, never()).getQueueUrl(any(GetQueueUrlRequest.class));
    }

    private SendMessageRequest sentRequest() {
        ArgumentCaptor<SendMessageRequest> request = ArgumentCaptor.forClass(SendMessageRequest.class);
        verify(sqsAsyncClient).sendMessage(request.capture());
        return request.getValue();
    }
}
