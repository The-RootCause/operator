package com.platform.application.handoff;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class HandoffInboundWebhookServiceTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static final String SECRET = "test-inbound-secret-not-real";

    @Test
    void bearerAuth() {
        assertThat(HandoffInboundWebhookService.authenticates(SECRET, "{}", "{}", "Bearer " + SECRET, null, null)).isTrue();
        assertThat(HandoffInboundWebhookService.authenticates(SECRET, "{}", "{}", "bearer " + SECRET, null, null)).isTrue();
        assertThat(HandoffInboundWebhookService.authenticates(SECRET, "{}", "{}", "Bearer nope", null, null)).isFalse();
        assertThat(HandoffInboundWebhookService.authenticates(SECRET, "{}", "{}", SECRET, null, null)).isFalse();
        assertThat(HandoffInboundWebhookService.authenticates(SECRET, "{}", "{}", null, null, null)).isFalse();
    }

    @Test
    void voiceflowHmacSignature_primaryOrSecondary_rawOrReserialized_withinFiveMinutes() {
        String raw = "{ \"projectId\": \"p\", \"events\": [] }";
        String compact = "{\"projectId\":\"p\",\"events\":[]}";
        String ts = String.valueOf(Instant.now().getEpochSecond());
        String rawSig = HandoffInboundWebhookService.hmacBase64(SECRET, ts + raw);
        String compactSig = HandoffInboundWebhookService.hmacBase64(SECRET, ts + compact);

        assertThat(HandoffInboundWebhookService.authenticates(SECRET, raw, compact, null, "primary=" + rawSig, ts)).isTrue();
        assertThat(HandoffInboundWebhookService.authenticates(SECRET, raw, compact, null, "primary=" + compactSig, ts)).isTrue();
        assertThat(HandoffInboundWebhookService.authenticates(SECRET, raw, compact, null,
                "primary=AAAA secondary=" + rawSig, ts)).isTrue();
        assertThat(HandoffInboundWebhookService.authenticates(SECRET, raw, compact, null, "primary=AAAA", ts)).isFalse();
        assertThat(HandoffInboundWebhookService.authenticates("hsk_other", raw, compact, null, "primary=" + rawSig, ts)).isFalse();

        String stale = String.valueOf(Instant.now().getEpochSecond() - 301);
        String staleSig = HandoffInboundWebhookService.hmacBase64(SECRET, stale + raw);
        assertThat(HandoffInboundWebhookService.authenticates(SECRET, raw, compact, null, "primary=" + staleSig, stale)).isFalse();
        assertThat(HandoffInboundWebhookService.authenticates(SECRET, raw, compact, null, "primary=" + rawSig, "abc")).isFalse();
    }

    @Test
    void eventValidation() throws Exception {
        assertThat(validate("{\"id\":\"e\",\"conversationId\":\"c\",\"timestamp\":\"t\",\"type\":\"agent.joined\",\"agent\":{\"name\":\"Sam\"}}")).isNull();
        assertThat(validate("{\"id\":\"e\",\"conversationId\":\"c\",\"timestamp\":\"t\",\"type\":\"agent.joined\",\"agent\":{}}"))
                .contains("agent.name");
        assertThat(validate("{\"conversationId\":\"c\",\"timestamp\":\"t\",\"type\":\"agent.joined\"}")).contains("id is required");
        assertThat(validate("{\"id\":\"e\",\"conversationId\":\"c\",\"timestamp\":\"t\",\"type\":\"message.received\",\"agent\":{\"name\":\"S\"}}"))
                .contains("text is required");
        assertThat(validate("{\"id\":\"e\",\"conversationId\":\"c\",\"timestamp\":\"t\",\"type\":\"file.received\",\"agent\":{\"name\":\"S\"},\"file\":{\"name\":\"a.pdf\"}}"))
                .contains("file.url is required");
        assertThat(validate("{\"id\":\"e\",\"conversationId\":\"c\",\"timestamp\":\"t\",\"type\":\"file.received\",\"agent\":{\"name\":\"S\"},\"file\":{\"url\":\"javascript:alert(1)\"}}"))
                .contains("http(s)");
        assertThat(validate("{\"id\":\"e\",\"conversationId\":\"c\",\"timestamp\":\"t\",\"type\":\"file.received\",\"agent\":{\"name\":\"S\"},\"file\":{\"url\":\"https://x.test/a.png\",\"size\":12}}"))
                .isNull();
        assertThat(validate("{\"id\":\"e\",\"conversationId\":\"c\",\"timestamp\":\"t\",\"type\":\"conversation.ended\"}")).isNull();
        assertThat(validate("{\"id\":\"e\",\"conversationId\":\"c\",\"timestamp\":\"t\",\"type\":\"agent.typing\"}")).contains("unsupported");
    }

    static String validate(String json) throws Exception {
        return HandoffInboundWebhookService.validate(JSON.readTree(json));
    }
}
