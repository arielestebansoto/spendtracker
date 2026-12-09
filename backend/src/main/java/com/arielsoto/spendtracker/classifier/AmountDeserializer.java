package com.arielsoto.spendtracker.classifier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ValueDeserializer;

import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AmountDeserializer extends ValueDeserializer<BigDecimal> {

    private static final Logger log = LoggerFactory.getLogger(AmountDeserializer.class);

    // An amount written as text: digits grouped by 3 with '.' or ',' are thousands, and 1 or 2 digits after
    // the last separator are the decimals. 40000.00, 40.000,00, 40,000.00 and 40.000 all read; a format
    // that fits neither reading, such as 4000.000, is not guessed.
    private static final Pattern TEXT_AMOUNT = Pattern.compile("(\\d{1,3}(?:[.,]\\d{3})+|\\d+)(?:[.,](\\d{1,2}))?");

    @Override
    public BigDecimal deserialize(JsonParser parser, DeserializationContext context) throws JacksonException {
        JsonNode node = context.readTree(parser);
        return readAmount(node);
    }

    /**
     * Reads an amount the model returned as a number or, despite the prompt, as text such as "$40.000,00".
     * Returns null for a missing amount or for text that is not clearly one.
     */
    private BigDecimal readAmount(JsonNode node) {
        if (node.isNumber()) {
            return node.decimalValue();
        }

        if (!node.isString()) {
            log.warn("bedrock_amount_unreadable value={}", node);
            return null;
        }

        Matcher matcher = TEXT_AMOUNT.matcher(node.asString().replace("$", "").replaceAll("\\s", ""));

        if (!matcher.matches()) {
            log.warn("bedrock_amount_unreadable value={}", node.asString());
            return null;
        }

        String integerPart = matcher.group(1).replaceAll("[.,]", "");
        String decimals = matcher.group(2);

        return new BigDecimal(decimals == null ? integerPart : integerPart + "." + decimals);
    }
}
