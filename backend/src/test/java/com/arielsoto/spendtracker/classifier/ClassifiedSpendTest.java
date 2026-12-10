package com.arielsoto.spendtracker.classifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.LIST;

import org.junit.jupiter.api.Test;
import org.springframework.ai.converter.BeanOutputConverter;

class ClassifiedSpendTest {

    // The prompt asks for a null date when the receipt shows none: the JSON Schema sent with it must allow that,
    // or the model is told to invent one.
    @Test
    void schema_requiresEveryFieldButTheDate() {
        BeanOutputConverter<ClassifiedSpend> converter = new BeanOutputConverter<>(ClassifiedSpend.class);

        assertThat(converter.getJsonSchemaMap().get("required"))
            .asInstanceOf(LIST)
            .containsExactlyInAnyOrder("amount", "category", "description", "items");
    }
}
