package com.platform.application.handoff;

import com.platform.application.runtime.RuntimeFileRef;
import com.platform.persistence.jpa.entity.ConversationHandoffEntity;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class HandoffTransitionsTest {

    ConversationHandoffEntity handoff() {
        return ConversationHandoffEntity.builder().id(UUID.randomUUID()).conversationId(UUID.randomUUID())
                .agentName("Sam").agentExternalId("a1").agentAvatarUrl("https://x.test/sam.png").build();
    }

    @Test
    void imageFileIsAVisualTrace_otherFilesATextTraceWithAFileLink() {
        ConversationHandoffEntity h = handoff();
        RuntimeFileRef image = new RuntimeFileRef("https://x.test/a.png", "image/png", "a.png", 10L, null);
        List<Map<String, Object>> traces = HandoffTransitions.fileTraces(h, image, "Here you go");
        assertThat(traces).extracting(t -> t.get("type")).containsExactly("text", "visual");
        @SuppressWarnings("unchecked")
        Map<String, Object> visual = (Map<String, Object>) traces.get(1).get("payload");
        assertThat(visual).containsEntry("visualType", "image").containsEntry("image", "https://x.test/a.png");
        assertThat(HandoffTransitions.fileTraces(h, image, null)).extracting(t -> t.get("type")).containsExactly("visual");

        RuntimeFileRef pdf = new RuntimeFileRef("https://x.test/a.pdf", "application/pdf", "a.pdf", 99L, null);
        List<Map<String, Object>> pdfTraces = HandoffTransitions.fileTraces(h, pdf, null);
        assertThat(pdfTraces).hasSize(1);
        assertThat(pdfTraces.get(0).get("type")).isEqualTo("text");
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) pdfTraces.get(0).get("payload");
        assertThat(payload.get("message")).isEqualTo("a.pdf");
        assertThat(payload.get("file")).isEqualTo(Map.of("url", "https://x.test/a.pdf", "filename", "a.pdf",
                "mimeType", "application/pdf", "size", 99L));
    }
}
