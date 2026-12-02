package com.platform.application.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.application.validation.InvalidFieldException;
import com.platform.persistence.jpa.entity.WebhookSubscriptionEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.WebhookSubscriptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** URL validation on create/update, and secret rotation. */
class WebhookSubscriptionQueryServiceTest {

    private static final UUID ENV = UUID.randomUUID();

    private WebhookSubscriptionRepository repository;
    private AesGcmCipher cipher;
    private WebhookSubscriptionQueryService service;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @BeforeEach
    void setUp() throws Exception {
        repository = mock(WebhookSubscriptionRepository.class);
        cipher = mock(AesGcmCipher.class);
        when(cipher.encryptToBase64(anyString())).thenAnswer(inv -> "enc:" + inv.getArgument(0));
        when(repository.save(any())).thenAnswer(inv -> {
            WebhookSubscriptionEntity entity = inv.getArgument(0);
            if (entity.getId() == null) {
                entity.setId(UUID.randomUUID());
            }
            return entity;
        });
        InetAddress publicIp = InetAddress.getByName("93.184.216.34");
        WebhookUrlPolicy policy = new WebhookUrlPolicy(false, host -> host.equals("hooks.example.com")
                ? new InetAddress[] {publicIp}
                : InetAddress.getAllByName(host.matches("[0-9.]+") ? host : "0.0.0.0"));
        service = new WebhookSubscriptionQueryService(repository, mock(EnvironmentRepository.class),
                mock(ProjectRepository.class), cipher, mock(AuditService.class), objectMapper, policy);
    }

    private WebhookSubscriptionEntity stored(String url, boolean enabled) {
        WebhookSubscriptionEntity entity = WebhookSubscriptionEntity.builder()
                .id(UUID.randomUUID()).environmentId(ENV).url(url).secret("enc:whsec_old")
                .eventTypes(objectMapper.valueToTree(List.of("conversation.started")))
                .enabled(enabled).createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(repository.findById(entity.getId())).thenReturn(Optional.of(entity));
        return entity;
    }

    @Test
    void createRejectsGarbageAndMetadataUrlsAsUrlFieldErrors() {
        for (String url : List.of("not a url", "http://169.254.169.254/latest/meta-data", "http://127.0.0.1/")) {
            InvalidFieldException e = assertThrows(InvalidFieldException.class,
                    () -> service.create(ENV, url, List.of("conversation.started"), "user"));
            assertEquals("url", e.field(), url);
        }
        verify(repository, never()).save(any());
    }

    @Test
    void createStoresAValidUrl() {
        CreatedWebhookSubscription created = service.create(ENV, " https://hooks.example.com/x ",
                List.of("conversation.started"), "user");
        assertEquals("https://hooks.example.com/x", created.summary().url());
        assertTrue(created.secret().startsWith("whsec_"));
    }

    @Test
    void eventTypesAreRequiredAndValidated() {
        assertEquals("eventTypes", assertThrows(InvalidFieldException.class,
                () -> service.create(ENV, "https://hooks.example.com/", List.of(), "user")).field());
        assertEquals("eventTypes", assertThrows(InvalidFieldException.class,
                () -> service.create(ENV, "https://hooks.example.com/", List.of("nope"), "user")).field());
    }

    @Test
    void updateValidatesAChangedUrl() {
        WebhookSubscriptionEntity entity = stored("https://hooks.example.com/", true);
        assertEquals("url", assertThrows(InvalidFieldException.class, () -> service.update(ENV, entity.getId(),
                "http://169.254.169.254/", List.of("conversation.started"), true, "user")).field());
    }

    @Test
    void aLegacyBlockedRowCanBeDisabledButNotReEnabled() {
        WebhookSubscriptionEntity legacy = stored("http://169.254.169.254/latest/meta-data", true);

        WebhookSubscriptionSummary disabled = service.update(ENV, legacy.getId(), legacy.getUrl(),
                List.of("conversation.started"), false, "user").orElseThrow();
        assertFalse(disabled.enabled());

        assertThrows(InvalidFieldException.class, () -> service.update(ENV, legacy.getId(), legacy.getUrl(),
                List.of("conversation.started"), true, "user"));
    }

    @Test
    void rotateSecretIssuesANewPlaintextSecretOnceAndStoresItEncrypted() {
        WebhookSubscriptionEntity entity = stored("https://hooks.example.com/", true);

        CreatedWebhookSubscription rotated = service.rotateSecret(ENV, entity.getId(), "user").orElseThrow();
        assertTrue(rotated.secret().startsWith("whsec_"));
        assertEquals("enc:" + rotated.secret(), entity.getSecret());
        assertNotEquals("enc:whsec_old", entity.getSecret());
    }

    @Test
    void rotateSecretIsScopedToTheEnvironment() {
        WebhookSubscriptionEntity entity = stored("https://hooks.example.com/", true);
        assertTrue(service.rotateSecret(UUID.randomUUID(), entity.getId(), "user").isEmpty());
        assertEquals("enc:whsec_old", entity.getSecret());
    }
}
