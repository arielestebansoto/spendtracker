package com.arielsoto.spendtracker.config;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.core.env.StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.bootstrap.BootstrapRegistry;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParametersByPathRequest;
import software.amazon.awssdk.services.ssm.model.GetParametersByPathResponse;
import software.amazon.awssdk.services.ssm.model.Parameter;
import software.amazon.awssdk.services.ssm.model.SsmException;

// The prod profile imports its settings from Parameter Store and maps them in application-prod.yml (ADR 0009). Each test starts a
// bare Spring application with the real config files, a fake set of environment variables, and a mocked SsmClient
// registered in the bootstrap context, where the library looks for one before creating its own. Nothing calls AWS.
class ParameterStoreImportTest {

    // Each parameter below /spendtracker/prod/ that application-prod.yml maps, and the setting it fills.
    private static final Map<String, String> REQUIRED = Map.ofEntries(
        entry("database/url", "spring.datasource.url"),
        entry("database/username", "spring.datasource.username"),
        entry("database/password", "spring.datasource.password"),
        entry("oauth/github/client-id", "spring.security.oauth2.client.registration.github.client-id"),
        entry("oauth/github/client-secret", "spring.security.oauth2.client.registration.github.client-secret"),
        entry("oauth/google/client-id", "spring.security.oauth2.client.registration.google.client-id"),
        entry("oauth/google/client-secret", "spring.security.oauth2.client.registration.google.client-secret"),
        entry("oauth/success-url", "app.oauth2.default-success-url"),
        entry("cors/allowed-origins", "app.cors.allowed-origins"),
        entry("s3/bucket-name", "app.storage.s3.bucket-name"),
        entry("sqs/receipt-extraction-queue-url", "app.sqs.receipt-extraction-queue-url"),
        entry("sqs/spend-enrichment-queue-url", "app.sqs.spend-enrichment-queue-url")
    );

    private static final Map<String, String> OPTIONAL = Map.ofEntries(
        entry("oauth/failure-url", "app.oauth2.failure-url"),
        entry("access/allowlist-enabled", "app.access.allowlist-enabled"),
        entry("bedrock/model-id", "spring.ai.bedrock.converse.chat.model"),
        entry("uploads/per-minute", "app.receipt-upload-limit.per-minute"),
        entry("uploads/per-day", "app.receipt-upload-limit.per-day")
    );

    private final SsmClient ssm = mock(SsmClient.class);

    // The prod .env keeps only what is needed before Parameter Store can be read (docs/deploy.md).
    @Test
    void prodTakesEverySettingFromParameterStore() {
        Map<String, String> all = new HashMap<>(REQUIRED);
        all.putAll(OPTIONAL);
        givenParameters(all.keySet());

        try (ConfigurableApplicationContext context = start("prod", Map.of("AWS_REGION", "us-east-1"))) {
            all.forEach((parameter, setting) ->
                assertThat(context.getEnvironment().getProperty(setting)).as(setting).isEqualTo(valueOf(parameter))
            );
        }

        ArgumentCaptor<GetParametersByPathRequest> request = ArgumentCaptor.forClass(GetParametersByPathRequest.class);
        verify(ssm).getParametersByPath(request.capture());
        assertThat(request.getValue().path()).isEqualTo("/spendtracker/prod/");
        assertThat(request.getValue().recursive()).isTrue();
        assertThat(request.getValue().withDecryption()).isTrue();
    }

    @Test
    void prodUsesTheDefaultsWithoutTheOptionalParameters() {
        givenParameters(REQUIRED.keySet());

        try (ConfigurableApplicationContext context = start("prod", Map.of())) {
            Environment environment = context.getEnvironment();

            assertThat(environment.getProperty("app.oauth2.failure-url")).isEqualTo(valueOf("oauth/success-url"));
            assertThat(environment.getProperty("app.access.allowlist-enabled")).isEqualTo("true");
            assertThat(environment.getProperty("spring.ai.bedrock.converse.chat.model")).isEqualTo("amazon.nova-micro-v1:0");
            assertThat(environment.getProperty("app.receipt-upload-limit.per-minute")).isEqualTo("5");
            assertThat(environment.getProperty("app.receipt-upload-limit.per-day")).isEqualTo("30");
        }
    }

    // Spring also looks up ${s3.bucket-name} as the environment variable S3_BUCKET_NAME, and an environment variable
    // wins: a line left in the prod .env can hide its parameter.
    @Test
    void aLineLeftInEnvCanHideItsParameter() {
        givenParameters(REQUIRED.keySet());

        try (ConfigurableApplicationContext context = start("prod", Map.of("S3_BUCKET_NAME", "from-env"))) {
            assertThat(context.getEnvironment().getProperty("app.storage.s3.bucket-name")).isEqualTo("from-env");
        }
    }

    // Better than starting with no database or login settings, for example when the instance role cannot read
    // the path.
    @Test
    void prodDoesNotStartWhenParameterStoreCannotBeRead() {
        when(ssm.getParametersByPath(any(GetParametersByPathRequest.class)))
            .thenThrow(SsmException.builder().message("not authorized to perform ssm:GetParametersByPath").build());

        assertThatThrownBy(() -> start("prod", Map.of()).close())
            .hasStackTraceContaining("not authorized to perform ssm:GetParametersByPath");
    }

    @Test
    void devTakesItsSettingsFromEnv() {
        try (ConfigurableApplicationContext context = start("dev", Map.of("DB_PASS", "from-env"))) {
            assertThat(context.getEnvironment().getProperty("spring.datasource.password")).isEqualTo("from-env");
        }

        verifyNoInteractions(ssm);
    }

    private ConfigurableApplicationContext start(String profile, Map<String, Object> environmentVariables) {
        // Replaces the machine's environment variables, so the ones of the shell running the tests cannot leak in.
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().replace(
            SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
            new SystemEnvironmentPropertySource(SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, new HashMap<>(environmentVariables))
        );

        return new SpringApplicationBuilder(NoBeans.class)
            .web(WebApplicationType.NONE)
            .environment(environment)
            .profiles(profile)
            .addBootstrapRegistryInitializer(
                registry -> registry.register(SsmClient.class, BootstrapRegistry.InstanceSupplier.of(ssm))
            )
            // The main config files: the test classpath has its own application.yml, which hides them. Gradle runs
            // the tests from the backend directory.
            .properties("spring.config.location=file:src/main/resources/")
            .run();
    }

    private void givenParameters(Collection<String> names) {
        Parameter[] parameters = names.stream()
            .map(name -> Parameter.builder().name("/spendtracker/prod/" + name).value(valueOf(name)).build())
            .toArray(Parameter[]::new);

        when(ssm.getParametersByPath(any(GetParametersByPathRequest.class)))
            .thenReturn(GetParametersByPathResponse.builder().parameters(parameters).build());
    }

    private static String valueOf(String parameter) {
        return "value of " + parameter;
    }

    @Configuration(proxyBeanMethods = false)
    static class NoBeans {
    }
}
