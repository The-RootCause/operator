import { queryOptions } from '@tanstack/react-query';
import { modelConfigKeys } from '@/features/platform/model-configs/api/queries';
import {
  getAgent,
  getAgentModelOptions,
  getAgentConversationCount,
  getAgentKnowledgeBaseLinkCandidates,
  getAgentKnowledgeBaseLinks,
  getAgentReachability,
  getAgentToolGrantCandidates,
  getAgentToolGrants,
  getAgents
} from './service';

export const agentKeys = {
  all: ['agents'] as const,
  list: (envId: string) => [...agentKeys.all, 'list', envId] as const,
  detail: (envId: string, agentId: string) => [...agentKeys.all, 'detail', envId, agentId] as const
};

/**
 * Chat-capable model configs for the agent model pickers (see `getAgentModelOptions`). Keyed under
 * `modelConfigKeys.all` so any model-config/connection mutation that invalidates that prefix also
 * refreshes this list.
 */
export const agentModelOptionsQueryOptions = (projectId: string) =>
  queryOptions({
    queryKey: [...modelConfigKeys.all, 'agent-chat-options', projectId] as const,
    queryFn: () => getAgentModelOptions(projectId)
  });

export const agentsQueryOptions = (envId: string) =>
  queryOptions({
    queryKey: agentKeys.list(envId),
    queryFn: () => getAgents(envId)
  });

export const agentQueryOptions = (envId: string, agentId: string) =>
  queryOptions({
    queryKey: agentKeys.detail(envId, agentId),
    queryFn: () => getAgent(envId, agentId)
  });

/**
 * The Remove-button confirm dialog's precheck — how many conversations would cascade-delete along
 * with the agent. Own key factory (not nested under `agentKeys`) since it's fetched lazily, only
 * while that dialog is open (`enabled: removeDialogOpen` in `agent-form.tsx`), not alongside the
 * agent's own detail query.
 */
export const agentConversationCountKeys = {
  all: ['agent-conversation-count'] as const,
  detail: (envId: string, agentId: string) => [...agentConversationCountKeys.all, envId, agentId] as const
};

export const agentConversationCountQueryOptions = (envId: string, agentId: string) =>
  queryOptions({
    queryKey: agentConversationCountKeys.detail(envId, agentId),
    queryFn: () => getAgentConversationCount(envId, agentId)
  });

/**
 * The Remove-button confirm dialog's blocking safety check — same lazy-while-open treatment as
 * `agentConversationCountQueryOptions` above, own key factory for the same reason.
 */
export const agentReachabilityKeys = {
  all: ['agent-reachability'] as const,
  detail: (envId: string, agentId: string) => [...agentReachabilityKeys.all, envId, agentId] as const
};

export const agentReachabilityQueryOptions = (envId: string, agentId: string) =>
  queryOptions({
    queryKey: agentReachabilityKeys.detail(envId, agentId),
    queryFn: () => getAgentReachability(envId, agentId)
  });

export const agentToolGrantKeys = {
  all: ['agent-tool-grants'] as const,
  list: (envId: string, agentId: string) =>
    [...agentToolGrantKeys.all, 'list', envId, agentId] as const,
  candidates: (envId: string, agentId: string) =>
    [...agentToolGrantKeys.all, 'candidates', envId, agentId] as const
};

export const agentToolGrantsQueryOptions = (envId: string, agentId: string) =>
  queryOptions({
    queryKey: agentToolGrantKeys.list(envId, agentId),
    queryFn: () => getAgentToolGrants(envId, agentId)
  });

export const agentToolGrantCandidatesQueryOptions = (envId: string, agentId: string) =>
  queryOptions({
    queryKey: agentToolGrantKeys.candidates(envId, agentId),
    queryFn: () => getAgentToolGrantCandidates(envId, agentId)
  });

export const agentKnowledgeBaseLinkKeys = {
  all: ['agent-knowledge-base-links'] as const,
  list: (envId: string, agentId: string) =>
    [...agentKnowledgeBaseLinkKeys.all, 'list', envId, agentId] as const,
  candidates: (envId: string, agentId: string) =>
    [...agentKnowledgeBaseLinkKeys.all, 'candidates', envId, agentId] as const
};

export const agentKnowledgeBaseLinksQueryOptions = (envId: string, agentId: string) =>
  queryOptions({
    queryKey: agentKnowledgeBaseLinkKeys.list(envId, agentId),
    queryFn: () => getAgentKnowledgeBaseLinks(envId, agentId)
  });

export const agentKnowledgeBaseLinkCandidatesQueryOptions = (envId: string, agentId: string) =>
  queryOptions({
    queryKey: agentKnowledgeBaseLinkKeys.candidates(envId, agentId),
    queryFn: () => getAgentKnowledgeBaseLinkCandidates(envId, agentId)
  });
