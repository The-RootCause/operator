package com.platform.application.variables;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.langchain4j.observability.TraceRecorderPort;
import com.platform.persistence.jpa.entity.AgentExecutionTraceEntity;
import com.platform.persistence.jpa.entity.SpanType;
import com.platform.persistence.jpa.repository.AgentExecutionTraceRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

/**
 * Real, persistence-backed implementation of {@code platform-langchain4j}'s
 * {@link TraceRecorderPort} — same define-the-port-there/implement-it-here inversion this module
 * already uses for {@link ToolVariablesPortImpl}. Lives alongside it (same package) since both back
 * {@code DelegatingSubagentTool}'s needs.
 */
@Component
public class TraceRecorderPortImpl implements TraceRecorderPort {

    private final AgentExecutionTraceRepository agentExecutionTraceRepository;

    public TraceRecorderPortImpl(AgentExecutionTraceRepository agentExecutionTraceRepository) {
        this.agentExecutionTraceRepository = agentExecutionTraceRepository;
    }

    @Override
    public void recordSpan(
            UUID conversationId,
            UUID agentId,
            UUID parentTraceId,
            SpanKind kind,
            JsonNode input,
            JsonNode output,
            Integer latencyMs,
            String error,
            Instant startedAt) {
        AgentExecutionTraceEntity trace = AgentExecutionTraceEntity.builder()
                .conversationId(conversationId)
                .agentId(agentId)
                .parentTraceId(parentTraceId)
                .spanType(switch (kind) {
                    case DELEGATION -> SpanType.DELEGATION;
                    case GUARDRAIL -> SpanType.GUARDRAIL;
                    default -> SpanType.TOOL_CALL;
                })
                .input(input)
                .output(output)
                .latencyMs(latencyMs)
                .error(error)
                .startedAt(startedAt != null ? startedAt : Instant.now())
                .build();
        agentExecutionTraceRepository.save(trace);
    }
}
