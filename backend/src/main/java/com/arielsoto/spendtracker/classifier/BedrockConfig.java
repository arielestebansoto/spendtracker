package com.arielsoto.spendtracker.classifier;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

@Configuration
@Profile("!test")
@ConditionalOnProperty(prefix = "app.aws.bedrock", name = "enabled", havingValue = "true")
public class BedrockConfig {
    @Bean
    public BedrockClassificationService bedrockClassificationService(
            ChatClient.Builder chatClientBuilder,
            Environment environment) {
        return new BedrockClassificationService(chatClientBuilder, environment);
    }
}
