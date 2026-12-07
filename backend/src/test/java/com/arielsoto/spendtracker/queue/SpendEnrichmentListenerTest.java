package com.arielsoto.spendtracker.queue;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.arielsoto.spendtracker.receipt.ReceiptProcessingService;

/**
 * The listener's own logic. Deleting the message on return and keeping it on an exception is
 * Spring Cloud AWS's job (ON_SUCCESS acknowledgement), checked against the dev queues in ADR 0005.
 */
@ExtendWith(MockitoExtension.class)
class SpendEnrichmentListenerTest {

    private static final int MAX_RECEIVE_COUNT = 3;

    @Mock
    private ReceiptProcessingService processingService;

    private SpendEnrichmentListener listener() {
        SqsProperties properties = new SqsProperties(
            "us-east-1", "extraction-url", "enrichment-url", MAX_RECEIVE_COUNT, true
        );
        return new SpendEnrichmentListener(properties, processingService);
    }

    @Test
    void validMessageIsProcessedAsNotTheLastAttempt() {
        UUID spendId = UUID.randomUUID();

        listener().onMessage(spendId.toString(), "message-id", 1);

        verify(processingService).processEnrichmentMessage(new SpendMessage(spendId, false), false);
    }

    // Reclassify sends "<spendId>:category-only"; the flag must reach the service.
    @Test
    void categoryOnlyMessageKeepsItsFlag() {
        UUID spendId = UUID.randomUUID();

        listener().onMessage(spendId + ":category-only", "message-id", 1);

        verify(processingService).processEnrichmentMessage(new SpendMessage(spendId, true), false);
    }

    @Test
    void messageAtTheMaxReceiveCountIsTheLastAttempt() {
        UUID spendId = UUID.randomUUID();

        listener().onMessage(spendId.toString(), "message-id", MAX_RECEIVE_COUNT);

        verify(processingService).processEnrichmentMessage(new SpendMessage(spendId, false), true);
    }

    // Returning normally makes the library delete the message: no retry could fix its body.
    @Test
    void malformedMessageReturnsWithoutProcessing() {
        listener().onMessage("not-a-uuid", "message-id", 1);

        verifyNoInteractions(processingService);
    }

    // The exception must escape, so the library keeps the message and SQS redelivers it.
    @Test
    void processingFailureEscapesTheListener() {
        UUID spendId = UUID.randomUUID();
        RuntimeException failure = new RuntimeException("boom");
        doThrow(failure).when(processingService).processEnrichmentMessage(new SpendMessage(spendId, false), false);

        RuntimeException thrown = assertThrows(
            RuntimeException.class,
            () -> listener().onMessage(spendId.toString(), "message-id", 1)
        );

        assertSame(failure, thrown);
    }
}
