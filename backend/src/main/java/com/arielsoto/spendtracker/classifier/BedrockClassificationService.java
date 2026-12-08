package com.arielsoto.spendtracker.classifier;

import com.arielsoto.spendtracker.category.Category;
import com.arielsoto.spendtracker.classificationrule.ClassificationRule;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.core.env.Environment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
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

    private final ChatClient chatClient;
    private final ObjectMapper objectMapper;
    private final Environment environment;

    public BedrockClassificationService(
        ChatClient.Builder chatClienBuilder,
        Environment environment
    ) {
        this.chatClient = chatClienBuilder.build();
        this.environment = environment;
        this.objectMapper = new ObjectMapper();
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
            if (isDev()) {
                log.debug("bedrock_request_prompt prompt={}", prompt);
            }

            ChatResponse response = chatClient.prompt()
                .user(prompt)
                .call()
                .chatResponse();
            
            String responseText = response.getResult().getOutput().getText();

            Usage usage = response.getMetadata().getUsage();
            long inputTokens = usage.getPromptTokens() != null ? usage.getPromptTokens() : 0;
            long outputTokens = usage.getCompletionTokens() != null ? usage.getCompletionTokens() : 0;

            if (isDev()) {
                log.debug("bedrock_response_raw\n{}", responseText);
            }

            ClassifiedSpend classifiedSpend = parseClassificationJson(responseText);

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

    private ClassifiedSpend parseClassificationJson(String json) {
        try {
            JsonNode root;
            try {
                root = objectMapper.readTree(json);
            } catch (Exception e) {
                int start = json.indexOf('{');
                int end = json.lastIndexOf('}');
                if (start == -1 || end == -1 || end <= start) {
                    log.error("No JSON object found in response: {}", json);
                    return new ClassifiedSpend(null, null, null, null, List.of());
                }
                root = objectMapper.readTree(json.substring(start, end + 1));
            }

            BigDecimal amount = readAmount(root.get("amount"));

            String category = root.has("category") && !root.get("category").isNull()
                ? root.get("category").asText() : null;

            String description = root.has("description") && !root.get("description").isNull()
                ? root.get("description").asText() : null;

            LocalDate date = root.has("date") && !root.get("date").isNull()
                ? LocalDate.parse(root.get("date").asText()) : null;

            List<ClassifiedSpend.ClassifiedItem> items = new ArrayList<>();
            if (root.has("items") && root.get("items").isArray()) {
                for (JsonNode itemNode : root.get("items")) {
                    BigDecimal itemAmount = readAmount(itemNode.get("amount"));
                    if (itemAmount == null) {
                        // An item without an amount cannot be saved, and must not cost the Spend its total.
                        log.warn("bedrock_item_skipped reason=no_readable_amount");
                        continue;
                    }
                    items.add(new ClassifiedSpend.ClassifiedItem(itemNode.get("description").asText(), itemAmount));
                }
            }

            return new ClassifiedSpend(amount, category, description, date, items);
        } catch (Exception e) {
            log.error("Failed to parse classification JSON", e);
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
