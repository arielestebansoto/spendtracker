package com.arielsoto.spendtracker.queue;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.awspring.cloud.autoconfigure.core.AwsAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.CredentialsProviderAutoConfiguration;
import io.awspring.cloud.autoconfigure.core.RegionProviderAutoConfiguration;
import io.awspring.cloud.autoconfigure.sqs.SqsAutoConfiguration;

// The publisher needs the SqsTemplate, which Spring Cloud AWS creates only while its SQS support is on.
// Creating the context calls no AWS API.
class SqsConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(
            RegionProviderAutoConfiguration.class,
            CredentialsProviderAutoConfiguration.class,
            AwsAutoConfiguration.class,
            SqsAutoConfiguration.class
        ))
        .withUserConfiguration(SqsConfig.class)
        .withPropertyValues("spring.cloud.aws.region.static=us-east-1");

    @Test
    void publishesThroughTheSqsTemplateByDefault() {
        contextRunner.run(context -> assertThat(context)
            .hasNotFailed()
            .getBean(ReceiptQueuePublisher.class)
            .isInstanceOf(SqsReceiptQueuePublisher.class));
    }

    // As in tests, where TestQueueConfig provides the publisher.
    @Test
    void createsNoPublisherWhenSpringCloudAwsSqsIsOff() {
        contextRunner
            .withPropertyValues("spring.cloud.aws.sqs.enabled=false")
            .run(context -> assertThat(context)
                .hasNotFailed()
                .doesNotHaveBean(ReceiptQueuePublisher.class));
    }
}
