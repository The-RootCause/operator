import { queryOptions } from '@tanstack/react-query';
import { getAgentHandoffSettings, getConversationHandoff, getHandoffIntegrations } from './service';

export const handoffKeys = {
  all: ['handoff'] as const,
  integrations: (projectId: string) => [...handoffKeys.all, 'integrations', projectId] as const,
  agentSettings: (envId: string, agentId: string) => [...handoffKeys.all, 'agent', envId, agentId] as const,
  conversation: (conversationId: string) => [...handoffKeys.all, 'conversation', conversationId] as const
};

export const handoffIntegrationsQueryOptions = (projectId: string) =>
  queryOptions({
    queryKey: handoffKeys.integrations(projectId),
    queryFn: () => getHandoffIntegrations(projectId)
  });

export const agentHandoffSettingsQueryOptions = (envId: string, agentId: string) =>
  queryOptions({
    queryKey: handoffKeys.agentSettings(envId, agentId),
    queryFn: () => getAgentHandoffSettings(envId, agentId)
  });

export const conversationHandoffQueryOptions = (conversationId: string) =>
  queryOptions({
    queryKey: handoffKeys.conversation(conversationId),
    queryFn: () => getConversationHandoff(conversationId)
  });
