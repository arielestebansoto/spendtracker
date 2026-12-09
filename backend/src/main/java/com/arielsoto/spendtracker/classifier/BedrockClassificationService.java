package com.arielsoto.spendtracker.classifier;

import com.arielsoto.spendtracker.category.Category;
import com.arielsoto.spendtracker.classificationrule.ClassificationRule;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.core.env.Environment;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class BedrockClassificationService {

    private static final Logger log = LoggerFactory.getLogger(BedrockClassificationService.class);

    // An amount written as text: digits grouped by 3 with '.' or ',' are thousands, and 1 or 2 digits after
    // the last separator are the decimals. 40000.00, 40.000,00, 40,000.00 and 40.000 all read; a format
    // that fits neither reading, such as 4000.000, is not guessed.
    private static final Pattern TEXT_AMOUNT = Pattern.compile("(\\d{1,3}(?:[.,]\\d{3})+|\\d+)(?:[.,](\\d{1,2}))?");
    private static final BeanOutputConverter<ClassifiedSpend> SPEND_FORMAT = new BeanOutputConverter<>(ClassifiedSpend.class);

    private final ChatClient chatClient;
    private final Environment environment;

    public BedrockClassificationService(
        ChatClient.Builder chatClientBuilder,
        Environment environment
    ) {
        this.chatClient = chatClientBuilder.build();
        this.environment = environment;
    }

    private boolean isDev() {
        return Arrays.asList(environment.getActiveProfiles()).contains("dev");
    }

    public ClassifiedSpendResult classify(
        String ocrText,
        List<Category> categories,
        List<ClassificationRule> rules
    ) {
        return invoke(ClassificationPrompt.buildPrompt(ocrText, categories, rules));
    }

    private ClassifiedSpendResult invoke(String prompt) {
        try {
            String userText = prompt + System.lineSeparator() + SPEND_FORMAT.getFormat();

            if (isDev()) {
                log.debug("bedrock_request_prompt prompt={}", userText);
            }

            ChatResponse response = chatClient.prompt()
                .user(userText)
                .call()
                .chatResponse();

            String responseText = response.getResult().getOutput().getText();

            Usage usage = response.getMetadata().getUsage();
            long inputTokens = usage.getPromptTokens() != null ? usage.getPromptTokens() : 0;
            long outputTokens = usage.getCompletionTokens() != null ? usage.getCompletionTokens() : 0;

            if (isDev()) {
                log.debug("bedrock_response_text\n{}", responseText);
            }

            ClassifiedSpend classifiedSpend = toClassifiedSpend(responseText);

            if (isDev()) {
                log.debug("bedrock_parsed_result amount={} category={} description={} date={} items={} inputTokens={} outputTokens={}",
                    classifiedSpend.amount(), classifiedSpend.category(), classifiedSpend.description(), classifiedSpend.date(), classifiedSpend.items(),
                    inputTokens, outputTokens);
            }

            Map<String, Object> rawResponse = new LinkedHashMap<>();
            rawResponse.put("text", responseText);
            rawResponse.put("finishReason", response.getResult().getMetadata().getFinishReason());
            rawResponse.put("inputTokens", inputTokens);
            rawResponse.put("outputTokens", outputTokens);
            rawResponse.put("requestId", response.getMetadata().getId());

            return new ClassifiedSpendResult(classifiedSpend, inputTokens, outputTokens, rawResponse);
        } catch (Exception e) {
            log.error("Bedrock classification failed", e);
            return new ClassifiedSpendResult(new ClassifiedSpend(null, null, null, null, List.of()), 0, 0, null);
        }
    }

    private ClassifiedSpend toClassifiedSpend(String text) {
        try {
            return SPEND_FORMAT.convert(text);
        } catch (RuntimeException e) {
            log.error("bedrock_answer_unparseable", e);
            return new ClassifiedSpend(null, null, null, null, List.of());
        }
    }

    /**
     * Reads an amount the model returned as a number or, despite the prompt, as text such as "$40.000,00".
     * Returns null for a missing amount or for text that is not clearly one, so a wrong amount is never saved.
     */
    private BigDecimal readAmount(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.decimalValue();
        }
        Matcher matcher = TEXT_AMOUNT.matcher(node.asText().replace("$", "").replaceAll("\\s", ""));
        if (!matcher.matches()) {
            log.warn("bedrock_amount_unreadable value={}", node.asText());
            return null;
        }
        String integerPart = matcher.group(1).replaceAll("[.,]", "");
        String decimals = matcher.group(2);
        return new BigDecimal(decimals == null ? integerPart : integerPart + "." + decimals);
    }
}
