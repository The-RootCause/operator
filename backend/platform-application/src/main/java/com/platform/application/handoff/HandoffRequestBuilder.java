package com.platform.application.handoff;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.config.HandoffProperties;
import com.platform.application.runtime.HandoffPort.SessionContext;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.ConversationMessageEntity;
import com.platform.persistence.jpa.entity.ConversationStateEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.ConversationStateRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.platform.application.handoff.HandoffSupport.firstNonBlank;
import static com.platform.application.handoff.HandoffSupport.truncate;
import static com.platform.application.handoff.HumanHandoffService.ROLE_HUMAN_AGENT;

/**
 * The body of the outbound {@code POST /conversations} (Voiceflow custom handoff contract):
 * {@code endUser} from the conversation state, the {@code context} with a summary and the last
 * {@code platform.handoff.transcript-turns} messages, {@code metadata} and the {@code voiceflow}
 * ids. Read-only.
 */
@Component
public class HandoffRequestBuilder {

    private final ConversationMessageRepository messageRepository;
    private final ConversationStateRepository stateRepository;
    private final int transcriptTurns;

    public HandoffRequestBuilder(ConversationMessageRepository messageRepository, ConversationStateRepository stateRepository,
                                 HandoffProperties properties) {
        this.messageRepository = messageRepository;
        this.stateRepository = stateRepository;
        this.transcriptTurns = Math.max(0, properties.transcriptTurns());
    }

    Map<String, Object> createBody(ConversationEntity conversation, EnvironmentEntity environment, ProjectEntity project,
                                   SessionContext ctx, String queueId, String summary, String reason, String trigger,
                                   UUID handoffId) {
        Map<String, String> vars = stringState(conversation.getId());
        Map<String, Object> endUser = new LinkedHashMap<>();
        String externalId = ctx != null && ctx.userId() != null && !ctx.userId().isBlank() ? ctx.userId() : conversation.getPrincipalId();
        endUser.put("externalId", externalId);
        endUser.put("name", firstNonBlank(vars.get("user_name"), vars.get("name")));
        endUser.put("email", vars.get("email"));
        endUser.put("phone", vars.get("phone"));
        endUser.put("locale", firstNonBlank(vars.get("locale"), "en"));

        Map<String, Object> context = new LinkedHashMap<>();
        context.put("type", "custom");
        context.put("summary", summary);
        context.put("transcript", transcript(conversation.getId()));

        Map<String, Object> metadata = new LinkedHashMap<>();
        if (reason != null && !reason.isBlank()) {
            metadata.put("reason", reason);
        }
        metadata.put("trigger", trigger.toLowerCase());
        metadata.put("handoffId", handoffId.toString());

        Map<String, Object> voiceflow = new LinkedHashMap<>();
        voiceflow.put("projectId", project.getId().toString());
        voiceflow.put("environmentId", environment.getId().toString());
        voiceflow.put("sessionId", ctx != null && ctx.sessionId() != null ? ctx.sessionId().toString() : conversation.getId().toString());
        voiceflow.put("transcriptId", conversation.getId().toString());
        voiceflow.put("channel", ctx != null && ctx.channel() != null ? ctx.channel() : "chat");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("endUser", endUser);
        body.put("queueId", queueId);
        body.put("context", context);
        body.put("metadata", metadata);
        body.put("voiceflow", voiceflow);
        return body;
    }

    /** Last {@code transcriptTurns} user/assistant(/human agent) messages as {@code {role, content, timestamp}}. */
    List<Map<String, Object>> transcript(UUID conversationId) {
        List<ConversationMessageEntity> messages = messageRepository.findByConversationIdOrderByCreatedAtAsc(conversationId)
                .stream()
                .filter(m -> "user".equals(m.getRole()) || "assistant".equals(m.getRole()) || ROLE_HUMAN_AGENT.equals(m.getRole()))
                .filter(m -> m.getContent() != null && !m.getContent().isBlank())
                .toList();
        int from = Math.max(0, messages.size() - transcriptTurns);
        List<Map<String, Object>> out = new ArrayList<>();
        for (ConversationMessageEntity m : messages.subList(from, messages.size())) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("role", "user".equals(m.getRole()) ? "user" : "assistant");
            entry.put("content", m.getContent());
            entry.put("timestamp", m.getCreatedAt() == null ? null : m.getCreatedAt().toString());
            out.add(entry);
        }
        return out;
    }

    /** A short summary with no LLM call: the reason plus the last few messages, truncated. */
    String generatedSummary(UUID conversationId, String reason) {
        List<Map<String, Object>> recent = transcript(conversationId);
        StringBuilder sb = new StringBuilder();
        if (reason != null && !reason.isBlank()) {
            sb.append("Reason: ").append(reason.trim()).append(". ");
        }
        int from = Math.max(0, recent.size() - 3);
        if (recent.isEmpty()) {
            sb.append("No messages yet.");
        } else {
            sb.append("Last messages: ");
            for (int i = from; i < recent.size(); i++) {
                Map<String, Object> entry = recent.get(i);
                sb.append("user".equals(entry.get("role")) ? "User: " : "Assistant: ")
                        .append(truncate(String.valueOf(entry.get("content")).replaceAll("\\s+", " "), 200));
                sb.append(i < recent.size() - 1 ? " | " : "");
            }
        }
        return truncate(sb.toString().trim(), 1000);
    }

    private Map<String, String> stringState(UUID conversationId) {
        Map<String, String> out = new LinkedHashMap<>();
        for (ConversationStateEntity row : stateRepository.findById_ConversationId(conversationId)) {
            JsonNode value = row.getValue();
            if (value != null && (value.isTextual() || value.isNumber()) && !value.asText().isBlank()) {
                out.put(row.getId().getKey(), value.asText());
            }
        }
        return out;
    }
}
