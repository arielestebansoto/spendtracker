package com.arielsoto.spendtracker.classifier;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.databind.annotation.JsonDeserialize;

public record ClassifiedSpend(
    @JsonDeserialize(using = AmountDeserializer.class) BigDecimal amount,
    String category,
    String description,
    // Not required in the JSON Schema sent to the model: the prompt asks for null when the receipt shows no date.
    @JsonProperty(required = false) LocalDate date,
    List<ClassifiedItem> items
) {
    public record ClassifiedItem(
        String description,
        @JsonDeserialize(using = AmountDeserializer.class) BigDecimal amount
    ) {}
}
