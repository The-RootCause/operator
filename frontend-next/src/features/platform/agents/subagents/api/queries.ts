import { queryOptions } from '@tanstack/react-query';
import { getSubagentCandidates, getSubagents } from './service';

export const subagentKeys = {
  all: ['subagents'] as const,
  list: (envId: string, agentId: string) => [...subagentKeys.all, 'list', envId, agentId] as const,
  candidates: (envId: string, agentId: string) => [...subagentKeys.all, 'candidates', envId, agentId] as const
};

export const subagentsQueryOptions = (envId: string, agentId: string) =>
  queryOptions({
    queryKey: subagentKeys.list(envId, agentId),
    queryFn: () => getSubagents(envId, agentId)
  });

export const subagentCandidatesQueryOptions = (envId: string, agentId: string) =>
  queryOptions({
    queryKey: subagentKeys.candidates(envId, agentId),
    queryFn: () => getSubagentCandidates(envId, agentId)
  });
