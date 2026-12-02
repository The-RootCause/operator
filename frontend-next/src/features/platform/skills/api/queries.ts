import { queryOptions } from '@tanstack/react-query';
import { getAgentSkills, getSkill, getSkills, getSkillToolGaps } from './service';

export const skillKeys = {
  all: ['skills'] as const,
  list: (envId: string) => [...skillKeys.all, 'list', envId] as const,
  detail: (envId: string, skillId: string) => [...skillKeys.all, 'detail', envId, skillId] as const,
  toolGaps: (envId: string, skillId: string) =>
    [...skillKeys.all, 'tool-gaps', envId, skillId] as const,
  agent: (envId: string, agentId: string) => [...skillKeys.all, 'agent', envId, agentId] as const
};

/**
 * Throws on a 404 — callers read `isSkillsUnavailableError(query.error)` to hide skills UI. Never
 * retried (a 4xx isn't retried anyway; a missing endpoint shouldn't be either).
 */
export const skillsQueryOptions = (envId: string) =>
  queryOptions({
    queryKey: skillKeys.list(envId),
    queryFn: () => getSkills(envId),
    retry: false
  });

/** Not gated on `'new'` — the editor opts out with `enabled: false`. */
export const skillQueryOptions = (envId: string, skillId: string) =>
  queryOptions({
    queryKey: skillKeys.detail(envId, skillId),
    queryFn: () => getSkill(envId, skillId)
  });

export const skillToolGapsQueryOptions = (envId: string, skillId: string) =>
  queryOptions({
    queryKey: skillKeys.toolGaps(envId, skillId),
    queryFn: () => getSkillToolGaps(envId, skillId),
    retry: false
  });

export const agentSkillsQueryOptions = (envId: string, agentId: string) =>
  queryOptions({
    queryKey: skillKeys.agent(envId, agentId),
    queryFn: () => getAgentSkills(envId, agentId),
    retry: false
  });
