package com.arielsoto.spendtracker.classifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.env.MockEnvironment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelRequest;
import software.amazon.awssdk.services.bedrockruntime.model.InvokeModelResponse;

@ExtendWith(MockitoExtension.class)
class BedrockClassificationServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Mock
    private BedrockRuntimeClient bedrockClient;

    // Returns what the service parsed when the model answers with modelJson, wrapped like a Nova response.
    private ClassifiedSpend classify(String modelJson) {
        ObjectNode body = MAPPER.createObjectNode();
        body.putObject("output").putObject("message").putArray("content").addObject().put("text", modelJson);
        body.putObject("usage").put("inputTokens", 100).put("outputTokens", 20);
        when(bedrockClient.invokeModel(any(InvokeModelRequest.class)))
            .thenReturn(InvokeModelResponse.builder().body(SdkBytes.fromUtf8String(body.toString())).build());

        BedrockClassificationService service = new BedrockClassificationService(
            bedrockClient, new BedrockProperties("model", Duration.ofSeconds(45)), new MockEnvironment()
        );
        return service.classify("receipt text", List.of(), List.of()).classified();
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
