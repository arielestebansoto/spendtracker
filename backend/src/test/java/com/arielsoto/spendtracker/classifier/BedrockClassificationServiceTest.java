package com.arielsoto.spendtracker.classifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.mock.env.MockEnvironment;

import com.fasterxml.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class BedrockClassificationServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Mock
    private ChatModel chatModel;

    // Classifies receiptText while the model answers with modelJson, using 100 input and 20 output tokens.
    private ClassifiedSpendResult classifyResult(String receiptText, String modelJson) {
        // ChatClient merges the model's default options into every request: a bare mock would return null.
        when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());
        Generation generation = new Generation(
            new AssistantMessage(modelJson), ChatGenerationMetadata.builder().finishReason("end_turn").build()
        );
        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
            .id("request-1")
            .usage(new DefaultUsage(100, 20))
            .build();
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(generation), metadata));

        BedrockClassificationService service = new BedrockClassificationService(
            ChatClient.builder(chatModel), new MockEnvironment()
        );
        return service.classify(receiptText, List.of(), List.of());
    }

    // Returns what the service parsed when the model answers with modelJson.
    private ClassifiedSpend classify(String modelJson) {
        return classifyResult("receipt text", modelJson).classified();
    }

    @Test
    void classify_readsTokensAndKeepsTheModelAnswerFromTheChatResponse() {
        String modelJson = withAmount("40000.00");

        ClassifiedSpendResult result = classifyResult("receipt text", modelJson);

        assertThat(result.inputTokens()).isEqualTo(100);
        assertThat(result.outputTokens()).isEqualTo(20);
        assertThat(result.rawResponse()).containsExactly(
            entry("text", modelJson),
            entry("finishReason", "end_turn"),
            entry("inputTokens", 100L),
            entry("outputTokens", 20L),
            entry("requestId", "request-1")
        );
    }

    // The prompt is sent as is: with no params, ChatClient does not run it through its template engine,
    // so braces in a Receipt cannot break the call.
    @Test
    void classify_sendsTheReceiptTextToTheModelUnchanged() {
        String receiptText = "TOTAL {40.000,00} <IVA>";

        classifyResult(receiptText, withAmount("40000.00"));

        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(prompt.capture());
        assertThat(prompt.getValue().getUserMessage().getText()).contains(receiptText);
    }

    private static String withAmount(String amountJson) {
        return """
            {"amount": %s, "category": "Otros", "description": "Transfer", "date": "2026-12-03", "items": []}
            """.formatted(amountJson);
    }

    @Test
    void classify_readsNumericAmount() {
        ClassifiedSpend classified = classify(withAmount("40000.00"));

        assertThat(classified.amount()).isEqualByComparingTo("40000.00");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "40000.00     | 40000.00",
        "40000        | 40000",
        "$ 40000.50   | 40000.50",
        "$40.000,00   | 40000.00",
        "40.000       | 40000",
        "1.234.567,89 | 1234567.89",
        "40,000.00    | 40000.00",
        "40,50        | 40.50",
    })
    void classify_readsAmountWrittenAsText(String text, String expected) {
        ClassifiedSpend classified = classify(withAmount(MAPPER.valueToTree(text).toString()));

        assertThat(classified.amount()).isEqualByComparingTo(expected);
    }

    // Ambiguous or not a number: the amount stays empty, so Enrichment fails instead of saving a wrong amount.
    @ParameterizedTest
    @ValueSource(strings = {"cuarenta mil", "", "4000.000", "40.000 00"})
    void classify_leavesAmountEmptyWhenTextIsNotAnAmount(String text) {
        ClassifiedSpend classified = classify(withAmount(MAPPER.valueToTree(text).toString()));

        assertThat(classified.amount()).isNull();
        assertThat(classified.description()).isEqualTo("Transfer");
    }

    @Test
    void classify_readsItemAmountWrittenAsText() {
        ClassifiedSpend classified = classify("""
            {"amount": 7558, "category": "Comida", "description": "Groceries", "date": null,
             "items": [{"description": "Yerba", "amount": "5.209,00"}, {"description": "Aceitunas", "amount": 2349}]}
            """);

        assertThat(classified.items()).hasSize(2);
        assertThat(classified.items().get(0).amount()).isEqualByComparingTo("5209.00");
        assertThat(classified.items().get(1).amount()).isEqualByComparingTo("2349");
    }

    // An item the model gave no readable amount is left out; it must not cost the Spend its total.
    @Test
    void classify_skipsItemWithoutReadableAmountAndKeepsTotal() {
        ClassifiedSpend classified = classify("""
            {"amount": 7558, "category": "Comida", "description": "Groceries", "date": null,
             "items": [{"description": "Yerba"}, {"description": "Aceitunas", "amount": 2349}]}
            """);

        assertThat(classified.amount()).isEqualByComparingTo("7558");
        assertThat(classified.items()).extracting(ClassifiedSpend.ClassifiedItem::description)
            .containsExactly("Aceitunas");
    }
}
