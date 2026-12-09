package com.arielsoto.spendtracker.classifier;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import tools.jackson.databind.annotation.JsonDeserialize;

public record ClassifiedSpend(
    @JsonDeserialize(using = AmountDeserializer.class) BigDecimal amount,
    String category,
    String description,
    LocalDate date,
    List<ClassifiedItem> items
) {
    public record ClassifiedItem(
        String description,
        @JsonDeserialize(using = AmountDeserializer.class) BigDecimal amount
    ) {}
}
