package com.arielsoto.spendtracker.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.awspring.cloud.autoconfigure.core.AwsAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.CredentialsProviderAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.RegionProviderAutoConfiguration;
import io.awspring.cloud.autoconfigure.s3.S3AutoConfiguration;
import io.awspring.cloud.s3.S3Template;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.client.config.SdkAdvancedClientOption;
import software.amazon.awssdk.services.s3.S3Client;

// The S3Client comes from Spring Cloud AWS (ADR 0007). Building it calls no AWS API.
class S3StorageConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(
            RegionProviderAutoConfiguration.class,
            CredentialsProviderAutoConfiguration.class,
            AwsAutoConfiguration.class,
            S3AutoConfiguration.class
        ))
        .withUserConfiguration(S3StorageConfig.class)
        .withPropertyValues(
            "spring.cloud.aws.region.static=us-east-1",
            "app.storage.s3.bucket-name=test-bucket",
            "app.storage.s3.api-call-timeout=PT10S"
        );

    // S3StorageService works through it.
    @Test
    void createsTheS3Template() {
        contextRunner.run(context -> assertThat(context).hasSingleBean(S3Template.class));
    }

    // Extraction's time budget depends on it (docs/sqs-provisioning.md), and it is not a library default.
    @Test
    void s3ClientHasTheApiCallTimeout() {
        contextRunner.run(context -> {
            ClientOverrideConfiguration configuration = overrideConfiguration(context.getBean(S3Client.class));

            assertThat(configuration.apiCallTimeout()).contains(Duration.ofSeconds(10));
        });
    }

    @Test
    void s3ClientKeepsTheConfigurationSpringCloudAwsSets() {
        contextRunner.run(context -> {
            ClientOverrideConfiguration configuration = overrideConfiguration(context.getBean(S3Client.class));

            assertThat(configuration.advancedOption(SdkAdvancedClientOption.USER_AGENT_SUFFIX))
                .hasValueSatisfying(userAgent -> assertThat(userAgent).startsWith("spring-cloud-aws/"));
        });
    }

    @Test
    void appDoesNotStartWithoutABucketName() {
        contextRunner
            .withPropertyValues("app.storage.s3.bucket-name=")
            .run(context -> assertThat(context)
                .hasFailed()
                .getFailure()
                .rootCause()
                .hasMessageContaining("app.storage.s3")
                .hasMessageContaining("bucketName"));
    }

    private static ClientOverrideConfiguration overrideConfiguration(S3Client s3Client) {
        return s3Client.serviceClientConfiguration().overrideConfiguration();
    }
}
