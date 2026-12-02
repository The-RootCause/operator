import { queryOptions } from '@tanstack/react-query';
import {
  getActiveAgent,
  getAgentGraph,
  getConversationStateValues,
  getConversationSystemVariables,
  getConversationTimeline,
  getConversations,
  type ConversationFilters
} from './service';

export const conversationKeys = {
  all: ['conversations'] as const,
  list: (envId: string, filters: ConversationFilters) => [...conversationKeys.all, 'list', envId, filters] as const,
  timeline: (conversationId: string) => [...conversationKeys.all, 'timeline', conversationId] as const,
  systemVariables: (conversationId: string) => [...conversationKeys.all, 'system-variables', conversationId] as const,
  activeAgent: (conversationId: string) => [...conversationKeys.all, 'active-agent', conversationId] as const,
  state: (conversationId: string) => [...conversationKeys.all, 'state', conversationId] as const
};

export const agentGraphKeys = {
  all: ['agent-graph'] as const,
  detail: (envId: string, agentId: string) => [...agentGraphKeys.all, envId, agentId] as const
};

export const conversationsQueryOptions = (envId: string, filters: ConversationFilters = {}) =>
  queryOptions({
    queryKey: conversationKeys.list(envId, filters),
    queryFn: () => getConversations(envId, filters)
  });

export const conversationTimelineQueryOptions = (conversationId: string) =>
  queryOptions({
    queryKey: conversationKeys.timeline(conversationId),
    queryFn: () => getConversationTimeline(conversationId)
  });

export const agentGraphQueryOptions = (envId: string, agentId: string) =>
  queryOptions({
    queryKey: agentGraphKeys.detail(envId, agentId),
    queryFn: () => getAgentGraph(envId, agentId)
  });

/** Always a fresh read (values move with the clock): no stale cache, refetch on open. */
export const conversationSystemVariablesQueryOptions = (conversationId: string) =>
  queryOptions({
    queryKey: conversationKeys.systemVariables(conversationId),
    queryFn: () => getConversationSystemVariables(conversationId),
    staleTime: 0
  });

export const activeAgentQueryOptions = (conversationId: string) =>
  queryOptions({
    queryKey: conversationKeys.activeAgent(conversationId),
    queryFn: () => getActiveAgent(conversationId)
  });

export const conversationStateQueryOptions = (conversationId: string) =>
  queryOptions({
    queryKey: conversationKeys.state(conversationId),
    queryFn: () => getConversationStateValues(conversationId)
  });
