package com.platform.application.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.langchain4j.assembly.ToolExecutionErrors;
import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentExecutionTraceEntity;
import com.platform.persistence.jpa.entity.ConversationEntity;
import com.platform.persistence.jpa.entity.SpanType;
import com.platform.persistence.jpa.repository.AgentExecutionTraceRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Read-side "tool calls history" table for an environment — every {@code TOOL_CALL} span across
 * every conversation in the environment, newest first, with the filters a self-hoster actually
 * wants when checking on a misbehaving tool: which agent called it, which tool, succeeded or
 * failed, and when. Deliberately scoped to {@code SpanType.TOOL_CALL} only — {@code DELEGATION}
 * spans (subagent hops) are a different concept, already visible in the per-conversation timeline
 * ({@link ConversationService#getTimeline}), and mixing the two here would make "toolName"
 * ambiguous between a real tool slug and a {@code delegate_to_<slug>} marker.
 *
 * <p><b>Success/failure, without a schema change</b>: {@code agent_execution_traces.error} is never
 * actually populated for a {@code TOOL_CALL} row — every executor funnels a caught exception
 * through {@code ToolExecutionErrors.sanitize}, which returns a generic, categorized string
 * <i>as the tool's own successful-looking {@code result}</i>, not as a thrown error the trace-
 * writing code could see. Every such message starts with {@link ToolExecutionErrors#ERROR_PREFIX}
 * — the one stable, already-shipped signal this service checks to classify success without
 * guessing at message formats or adding a new column.
 *
 * <p><b>Scale note, same pattern as {@code EnvironmentLookupImpl}'s documented gap</b>: traces have
 * no {@code environment_id} of their own, so this resolves the environment's conversation ids first
 * (there is no per-row environment column to index/query directly), then loads every matching
 * {@code TOOL_CALL} trace across all of them and filters/limits in memory — adequate for a
 * self-hosted instance's real conversation counts; a dedicated {@code environment_id} column (with
 * its own index) on the trace table would be the fix if that ever stops being true.
 *
 * <p><b>Fixed: a delegated subagent's own tool calls now reach this table too.</b> They used not to
 * — a gap that surfaced while verifying this feature (a real multi-subagent booking assistant only produced
 * 2 {@code TOOL_CALL} rows against 6 {@code DELEGATION} rows; the subagents' own tool executions
 * were nowhere in Postgres) — because {@code DelegatingSubagentTool.execute()} invokes the child
 * agent's assembled {@code Assistant} directly ({@code assistant.chat(task)}) rather than through
 * {@code ChatExecutionService.streamTurn}'s instrumented {@code ChatCallbacks}, the only code path
 * that wrote {@code TOOL_CALL} rows to Postgres at the time. Closed exactly the way this javadoc
 * used to say it would need to be: {@code platform-langchain4j}'s new {@code TraceRecorderPort}
 * (mirroring {@code ToolVariablesPort}'s define-here/implement-in-platform-application shape, see
 * {@code TraceRecorderPortImpl}) lets {@code DelegatingSubagentTool} itself persist a real
 * {@code TOOL_CALL}/{@code DELEGATION} row for each of the child's own tool calls, recursively at
 * any delegation depth — see that port's javadoc for the full story, including the deliberate
 * {@code parentTraceId} flattening ({@code ExecutionContext#rootTraceId()}, not the specific
 * delegation call's own trace) this service doesn't care about since it only reads
 * {@code SpanType.TOOL_CALL} rows by conversation, agnostic of their parent.
 */
@Service
public class ToolCallHistoryQueryService {

    public static final int DEFAULT_LIMIT = 200;

    private final ConversationRepository conversationRepository;
    private final AgentExecutionTraceRepository agentExecutionTraceRepository;
    private final AgentRepository agentRepository;
    private final ObjectMapper objectMapper;

    public ToolCallHistoryQueryService(
            ConversationRepository conversationRepository,
            AgentExecutionTraceRepository agentExecutionTraceRepository,
            AgentRepository agentRepository,
            ObjectMapper objectMapper) {
        this.conversationRepository = conversationRepository;
        this.agentExecutionTraceRepository = agentExecutionTraceRepository;
        this.agentRepository = agentRepository;
        this.objectMapper = objectMapper;
    }

    /** All filters optional — {@code null} means "don't filter on this dimension". */
    public record Filter(UUID agentId, String toolName, Boolean success, Instant from, Instant to) {

        static Filter empty() {
            return new Filter(null, null, null, null, null);
        }
    }

    public List<ToolCallHistoryEntry> list(UUID environmentId, Filter filter, int limit) {
        Filter effectiveFilter = filter != null ? filter : Filter.empty();
        List<UUID> conversationIds = conversationRepository.findByEnvironmentId(environmentId).stream()
                .map(ConversationEntity::getId)
                .toList();
        if (conversationIds.isEmpty()) {
            return List.of();
        }

        List<AgentExecutionTraceEntity> traces = agentExecutionTraceRepository
                .findByConversationIdInAndSpanTypeOrderByStartedAtDesc(conversationIds, SpanType.TOOL_CALL);

        List<AgentExecutionTraceEntity> filtered = traces.stream()
                .filter(t -> effectiveFilter.agentId() == null || effectiveFilter.agentId().equals(t.getAgentId()))
                .filter(t -> effectiveFilter.toolName() == null
                        || effectiveFilter.toolName().equals(TraceJsonFields.textField(t.getInput(), "name")))
                .filter(t -> effectiveFilter.from() == null || !t.getStartedAt().isBefore(effectiveFilter.from()))
                .filter(t -> effectiveFilter.to() == null || !t.getStartedAt().isAfter(effectiveFilter.to()))
                .filter(t -> effectiveFilter.success() == null || isSuccess(t) == effectiveFilter.success())
                .limit(limit)
                .toList();

        Map<UUID, AgentEntity> agentsById = agentRepository
                .findAllById(filtered.stream().map(AgentExecutionTraceEntity::getAgentId).collect(Collectors.toSet()))
                .stream()
                .collect(Collectors.toMap(AgentEntity::getId, a -> a));

        return filtered.stream().map(t -> toEntry(t, agentsById)).toList();
    }

    private static boolean isSuccess(AgentExecutionTraceEntity trace) {
        String result = TraceJsonFields.textField(trace.getOutput(), "result");
        return result == null || !result.startsWith(ToolExecutionErrors.ERROR_PREFIX);
    }

    private ToolCallHistoryEntry toEntry(AgentExecutionTraceEntity trace, Map<UUID, AgentEntity> agentsById) {
        AgentEntity agent = agentsById.get(trace.getAgentId());
        String toolName = TraceJsonFields.textField(trace.getInput(), "name");
        JsonNode arguments = TraceJsonFields.reparse(objectMapper, TraceJsonFields.fieldOrNull(trace.getInput(), "arguments"));
        JsonNode result = TraceJsonFields.reparse(objectMapper, TraceJsonFields.fieldOrNull(trace.getOutput(), "result"));
        return new ToolCallHistoryEntry(
                trace.getId(),
                trace.getConversationId(),
                trace.getAgentId(),
                agent != null ? agent.getSlug() : null,
                agent != null ? agent.getName() : null,
                toolName,
                arguments,
                result,
                isSuccess(trace),
                trace.getLatencyMs(),
                trace.getStartedAt());
    }
}
