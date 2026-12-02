package com.platform.application.handoff;

import com.platform.application.runtime.RuntimeFileRef;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class HandoffOutboundDispatcherTest {

    @Test
    void idempotencyKeyIsDeterministicPerConversationTurnAndPart() {
        UUID conversation = UUID.randomUUID();
        String a = HandoffOutboundDispatcher.idempotencyKey(conversation, "message", "turn-1", "text");
        assertThat(a).hasSize(64).isEqualTo(HandoffOutboundDispatcher.idempotencyKey(conversation, "message", "turn-1", "text"));
        assertThat(a).isNotEqualTo(HandoffOutboundDispatcher.idempotencyKey(conversation, "message", "turn-2", "text"));
        assertThat(a).isNotEqualTo(HandoffOutboundDispatcher.idempotencyKey(conversation, "message", "turn-1", "file-0"));
        assertThat(a).isNotEqualTo(HandoffOutboundDispatcher.idempotencyKey(UUID.randomUUID(), "message", "turn-1", "text"));
    }

    @Test
    void fileBodyUsesVoiceflowNamesPlusAliases() {
        Map<String, Object> body = HandoffOutboundDispatcher.fileBody(new RuntimeFileRef("https://x.test/f", "text/plain", "f.txt", 3L, "k"));
        assertThat(body).containsEntry("name", "f.txt").containsEntry("contentType", "text/plain")
                .containsEntry("filename", "f.txt").containsEntry("mimeType", "text/plain").containsEntry("size", 3L)
                .containsKey("expiresAt").doesNotContainKey("s3Key");
    }
}
