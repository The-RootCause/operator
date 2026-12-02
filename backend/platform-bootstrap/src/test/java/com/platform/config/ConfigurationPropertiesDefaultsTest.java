package com.platform.config;

import com.platform.api.socket.RuntimeSocketProperties;
import com.platform.application.config.AuthProperties;
import com.platform.application.config.ChatProperties;
import com.platform.application.config.FunctionsProperties;
import com.platform.application.config.GitHubProperties;
import com.platform.application.config.GitLabProperties;
import com.platform.application.config.GitWebhooksProperties;
import com.platform.application.config.GiteaProperties;
import com.platform.application.config.GitlessProperties;
import com.platform.application.config.HandoffProperties;
import com.platform.application.config.KbUploadsProperties;
import com.platform.application.config.KnowledgeProperties;
import com.platform.application.config.PlatformProperties;
import com.platform.application.config.RuntimeProperties;
import com.platform.application.config.StateProperties;
import com.platform.application.config.SystemVariablesProperties;
import com.platform.application.config.TranslationProperties;
import com.platform.application.config.WebhookProperties;
import com.platform.langchain4j.observability.export.ObservabilityProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every {@code @ConfigurationProperties} record's defaults, three ways: the documented literal
 * values, the record's own defaults ({@code @DefaultValue} / compact constructor, i.e. binding with
 * no properties at all) and {@code application.yml} with no env vars set. A default changed in only
 * one of the record and the YAML, or changed at all without updating this test, fails here.
 */
class ConfigurationPropertiesDefaultsTest {

    /** Every record, with its documented default. */
    private static final List<Object> DOCUMENTED_DEFAULTS = List.of(
            new PlatformProperties("http://localhost:23000"),
            new AuthProperties(new AuthProperties.Lockout(5, Duration.ofMinutes(15))),
            new ChatProperties(4, ""),
            new TranslationProperties(Duration.ofSeconds(30)),
            new SystemVariablesProperties("UTC"),
            new GitlessProperties(true),
            new WebhookProperties(false),
            new KnowledgeProperties(false),
            new KbUploadsProperties("./data/kb-uploads", new KbUploadsProperties.BlobGc(true, Duration.ofDays(7))),
            new HandoffProperties(false, Duration.ofSeconds(10), 3, Duration.ofMillis(500), 20),
            new RuntimeProperties(
                    new RuntimeProperties.Session(Duration.ofHours(24), Duration.ofMinutes(30)),
                    new RuntimeProperties.Files("./data/runtime-uploads", 20_971_520L, 10, Duration.ofHours(24), false, 50_000)),
            new FunctionsProperties(50, Duration.ofMinutes(5), 100_000, Duration.ofSeconds(60), 4, 200,
                    Duration.ofSeconds(2), 200, Duration.ofSeconds(15), 1_048_576L, Duration.ofSeconds(5),
                    Duration.ofSeconds(10)),
            new StateProperties(new StateProperties.SchemaDetection(true, true, 3)),
            new GitHubProperties("https://github.com", new GitHubProperties.Template("CHANGE_ME", "CHANGE_ME")),
            new GitLabProperties("https://gitlab.com", "CHANGE_ME", "https://gitlab.com", ""),
            new GiteaProperties("http://localhost:23001", "platform-bot", "CHANGE_ME", "http://localhost:23001", ""),
            new GitWebhooksProperties("http://host.docker.internal:28080", true),
            new RuntimeSocketProperties("0.0.0.0", 28082, "/v4/interact/socket", "", 65536, 5.0,
                    Duration.ofMinutes(30), Duration.ofSeconds(30), Duration.ofMillis(300)));

    @Test
    void recordDefaultsAreTheDocumentedDefaults() {
        Binder empty = new Binder(new MapConfigurationPropertySource(Map.of()));
        for (Object expected : DOCUMENTED_DEFAULTS) {
            assertThat(empty.bindOrCreate(prefix(expected.getClass()), expected.getClass()))
                    .as(expected.getClass().getSimpleName()).isEqualTo(expected);
        }
    }

    @Test
    void applicationYmlMirrorsTheRecordDefaults() throws IOException {
        Binder yaml = applicationYml();
        for (Object expected : DOCUMENTED_DEFAULTS) {
            assertThat(yaml.bindOrCreate(prefix(expected.getClass()), expected.getClass()))
                    .as(expected.getClass().getSimpleName() + " bound from application.yml").isEqualTo(expected);
        }
        ObservabilityProperties observability = yaml.bindOrCreate("platform.observability", ObservabilityProperties.class);
        assertThat(observability.isCaptureContent()).isTrue();
        assertThat(observability.isAllowPrivateTargets()).isFalse();
        assertThat(observability.getProjectName()).isEqualTo("platform");
        assertThat(observability.getServiceName()).isEqualTo("platform-backend");
        assertThat(observability.getCacheTtl()).isEqualTo(Duration.ofSeconds(30));
        assertThat(observability.getExporters()).isEmpty();
    }

    @Test
    void bindsLikeTheOldPlaceholdersDid() {
        Binder binder = new Binder(new MapConfigurationPropertySource(Map.of(
                "platform.translation.timeout", "45s",
                "platform.handoff.request-timeout", "PT3S",
                "platform.handoff.retry-initial-delay", "PT0.01S",
                "platform.git-webhooks.callback-base-url", "",
                "gitea.base-url", "http://gitea:3000",
                "gitlab.web-url", "",
                "platform.runtime.socket.port", "0",
                "platform.runtime.socket.allowed-origin", "",
                "kb.uploads.blob-gc.grace-period", "P1D")));

        assertThat(binder.bindOrCreate("platform.translation", TranslationProperties.class).timeout())
                .isEqualTo(Duration.ofSeconds(45));
        HandoffProperties handoff = binder.bindOrCreate("platform.handoff", HandoffProperties.class);
        assertThat(handoff.requestTimeout()).isEqualTo(Duration.ofSeconds(3));
        assertThat(handoff.retryInitialDelay()).isEqualTo(Duration.ofMillis(10));
        // An explicitly blank callback URL (GitWebhookEndpointIT) disables registration; it must not
        // fall back to the default.
        assertThat(binder.bindOrCreate("platform.git-webhooks", GitWebhooksProperties.class).callbackBaseUrl()).isEmpty();
        // web-url defaults to the *bound* base-url; an explicit blank stays blank (GitHostUrls -> null).
        assertThat(binder.bindOrCreate("gitea", GiteaProperties.class).webUrl()).isEqualTo("http://gitea:3000");
        assertThat(binder.bindOrCreate("gitlab", GitLabProperties.class).webUrl()).isEmpty();
        RuntimeSocketProperties socket = binder.bindOrCreate("platform.runtime.socket", RuntimeSocketProperties.class);
        assertThat(socket.port()).isZero();
        assertThat(socket.allowedOrigin()).isEmpty();
        assertThat(binder.bindOrCreate("kb.uploads", KbUploadsProperties.class).blobGc().gracePeriod())
                .isEqualTo(Duration.ofDays(1));
    }

    @Test
    void constraintsRejectOnlyValuesThatCouldNeverStart() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(SocketPropertiesConfig.class)
                .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class));

        runner.withPropertyValues("platform.runtime.socket.port=0")
                .run(context -> assertThat(context).hasNotFailed()
                        .getBean(RuntimeSocketProperties.class).extracting(RuntimeSocketProperties::port).isEqualTo(0));
        runner.withPropertyValues("platform.runtime.socket.port=70000")
                .run(context -> assertThat(context).hasFailed());
    }

    @EnableConfigurationProperties(RuntimeSocketProperties.class)
    static class SocketPropertiesConfig {
    }

    private static Binder applicationYml() throws IOException {
        List<PropertySource<?>> yaml = new YamlPropertySourceLoader()
                .load("application.yml", new ClassPathResource("application.yml"));
        return new Binder(ConfigurationPropertySources.from(yaml), new PropertySourcesPlaceholdersResolver(yaml));
    }

    private static String prefix(Class<?> type) {
        return AnnotationUtils.findAnnotation(type, ConfigurationProperties.class).prefix();
    }
}
