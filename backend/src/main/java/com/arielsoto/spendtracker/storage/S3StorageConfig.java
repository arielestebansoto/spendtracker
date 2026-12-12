package com.arielsoto.spendtracker.storage;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.awspring.cloud.autoconfigure.s3.S3ClientCustomizer;

/**
 * Spring Cloud AWS builds the S3Client, with the region and credentials from the AWS SDK default chains
 * (ADR 0007). This adds what its defaults lack.
 */
@Configuration
@EnableConfigurationProperties(S3Properties.class)
class S3StorageConfig {

    // Caps a whole call, retries included. The Extraction worker downloads the image, so this counts
    // towards the claim lease and the queue's visibility timeout. It copies the configuration Spring Cloud
    // AWS already set (its user agent): the lambda form of overrideConfiguration would replace it.
    @Bean
    S3ClientCustomizer s3ApiCallTimeout(S3Properties properties) {
        return builder -> builder.overrideConfiguration(
            builder.overrideConfiguration().toBuilder()
                .apiCallTimeout(properties.apiCallTimeout())
                .build()
        );
    }
}
