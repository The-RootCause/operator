package com.platform.application.agent;

import com.platform.persistence.jpa.entity.AgentEntity;
import com.platform.persistence.jpa.entity.AgentSubagentEdgeEntity;
import com.platform.persistence.jpa.entity.AgentToolGrantEntity;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentSubagentEdgeRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Shared reachability computation backing the agent-delete/tool-delete "is this still wired into
 * Oracle" safety check: a cycle-safe BFS from an environment's designated main ("Oracle") agent
 * ({@code EnvironmentEntity.mainAgentId}) over {@code agent_subagent_edges} (parent→child). BFS
 * both proves termination on a graph that is NOT guaranteed acyclic (a visited-set, exactly like
 * any textbook BFS — distinct from {@code ExecutionContext}'s unrelated runtime depth-limiting for
 * live delegation execution) and, as a side effect, gives the *shortest* Oracle→target path for
 * free, which is what a delete-confirm dialog wants to show the user.
 *
 * <p>Deliberately does not look at {@code AgentSubagentEdgeEntity}'s {@code canDelegate}/{@code
 * canReadOutput}/{@code isVisible} flags — a disabled-but-present edge still represents a real
 * stored relationship, and the question this service answers is "does a path of stored edges
 * exist", not "would a live chat turn actually delegate through it".
 *
 * <p>This is a separate service from {@link AgentGraphQueryService} on purpose: that service
 * builds a single agent's own one-hop neighborhood (tools/knowledge bases/subagents) for the
 * "Flow" display view, not a whole-graph reachability/shortest-path structure — extending it would
 * have meant bolting an unrelated multi-hop BFS onto a component whose contract callers currently
 * read as "one agent's direct edges". {@link AgentController}/{@link
 * com.platform.api.controller.ToolController} both call this service directly for their respective
 * {@code /reachability} endpoints, sharing exactly this one BFS implementation.
 */
@Service
public class AgentReachabilityQueryService {

    private final EnvironmentRepository environmentRepository;
    private final AgentRepository agentRepository;
    private final AgentSubagentEdgeRepository agentSubagentEdgeRepository;
    private final AgentToolGrantRepository agentToolGrantRepository;

    public AgentReachabilityQueryService(
            EnvironmentRepository environmentRepository,
            AgentRepository agentRepository,
            AgentSubagentEdgeRepository agentSubagentEdgeRepository,
            AgentToolGrantRepository agentToolGrantRepository) {
        this.environmentRepository = environmentRepository;
        this.agentRepository = agentRepository;
        this.agentSubagentEdgeRepository = agentSubagentEdgeRepository;
        this.agentToolGrantRepository = agentToolGrantRepository;
    }

    public record AgentRef(UUID id, String name, String slug) {
    }

    public record AgentReachability(boolean reachable, List<AgentRef> path) {
    }

    public record ToolReachableVia(AgentRef agent, List<AgentRef> path) {
    }

    public record ToolReachability(List<ToolReachableVia> reachableVia) {
    }

    /**
     * {@code reachable: false, path: null} both when the agent genuinely isn't reachable from
     * Oracle through any chain of stored {@code agent_subagent_edges}, and (gracefully, never an
     * exception) when the environment has no {@code mainAgentId} set yet (a legacy, pre-Oracle
     * environment).
     */
    public AgentReachability getAgentReachability(UUID environmentId, UUID agentId) {
        Map<UUID, List<AgentEntity>> pathsFromOracle = computePathsFromOracle(environmentId);
        List<AgentEntity> path = pathsFromOracle.get(agentId);
        if (path == null) {
            return new AgentReachability(false, null);
        }
        return new AgentReachability(true, toRefs(path));
    }

    /**
     * One entry per agent that (a) currently holds a grant on {@code toolId} in {@code
     * agent_tool_grants} and (b) is itself reachable from Oracle — an agent holding a grant but not
     * reachable from Oracle (e.g. an orphaned agent never wired into the delegation tree) is
     * deliberately excluded, since deleting the tool wouldn't touch anything live from Oracle's
     * perspective. Empty list when the environment has no {@code mainAgentId} set.
     */
    public ToolReachability getToolReachability(UUID environmentId, UUID toolId) {
        Map<UUID, List<AgentEntity>> pathsFromOracle = computePathsFromOracle(environmentId);
        if (pathsFromOracle.isEmpty()) {
            return new ToolReachability(List.of());
        }
        List<ToolReachableVia> reachableVia = agentToolGrantRepository.findById_ToolId(toolId).stream()
                .map(grant -> grant.getId().getAgentId())
                .distinct()
                .map(pathsFromOracle::get)
                .filter(Objects::nonNull)
                .map(path -> new ToolReachableVia(toRefs(path).get(path.size() - 1), toRefs(path)))
                .toList();
        return new ToolReachability(reachableVia);
    }

    /**
     * BFS from {@code environmentId}'s {@code mainAgentId}, keyed by agent id, each value being the
     * shortest Oracle→that-agent path (Oracle itself included, as a single-element path for its own
     * entry). Empty map when there's no {@code mainAgentId} or it doesn't resolve to a real agent.
     */
    private Map<UUID, List<AgentEntity>> computePathsFromOracle(UUID environmentId) {
        EnvironmentEntity environment = environmentRepository.findById(environmentId)
                .orElseThrow(() -> new NoSuchElementException("Environment not found: " + environmentId));
        UUID mainAgentId = environment.getMainAgentId();
        if (mainAgentId == null) {
            return Map.of();
        }
        Optional<AgentEntity> root = agentRepository.findById(mainAgentId);
        if (root.isEmpty()) {
            return Map.of();
        }

        Map<UUID, List<AgentEntity>> pathsByAgentId = new LinkedHashMap<>();
        pathsByAgentId.put(root.get().getId(), List.of(root.get()));
        Deque<UUID> queue = new ArrayDeque<>();
        queue.add(root.get().getId());

        while (!queue.isEmpty()) {
            UUID currentId = queue.poll();
            List<AgentEntity> currentPath = pathsByAgentId.get(currentId);
            for (AgentSubagentEdgeEntity edge : agentSubagentEdgeRepository.findById_ParentAgentId(currentId)) {
                UUID childId = edge.getId().getChildAgentId();
                // Visited-set check before enqueue: makes this cycle-safe (the stored edges are NOT
                // guaranteed acyclic) and, since this is BFS, guarantees the first path recorded for
                // any node is a shortest one.
                if (pathsByAgentId.containsKey(childId)) {
                    continue;
                }
                Optional<AgentEntity> child = agentRepository.findById(childId);
                if (child.isEmpty()) {
                    continue;
                }
                List<AgentEntity> childPath = new ArrayList<>(currentPath);
                childPath.add(child.get());
                pathsByAgentId.put(childId, childPath);
                queue.add(childId);
            }
        }
        return pathsByAgentId;
    }

    private static List<AgentRef> toRefs(List<AgentEntity> agents) {
        return agents.stream().map(a -> new AgentRef(a.getId(), a.getName(), a.getSlug())).toList();
    }
}
