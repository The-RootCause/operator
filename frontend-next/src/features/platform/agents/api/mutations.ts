'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import {
  createAgent,
  deleteAgent,
  replaceAgentKnowledgeBaseLinks,
  replaceAgentToolGrants,
  updateAgent,
  type CreateAgentInput,
  type KnowledgeBaseLinkWriteRequest,
  type UpdateAgentInput
} from './service';
import { agentKeys, agentKnowledgeBaseLinkKeys, agentToolGrantKeys } from './queries';
import { subagentKeys } from '../subagents/api/queries';
import type { ToolGrantWriteRequest } from '@/types/platform';

export function useCreateAgent(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: CreateAgentInput) => createAgent(envId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: agentKeys.list(envId) });
    }
  });
}

export function useUpdateAgent(envId: string, agentId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: UpdateAgentInput) => updateAgent(envId, agentId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: agentKeys.detail(envId, agentId) });
      queryClient.invalidateQueries({ queryKey: agentKeys.list(envId) });
    }
  });
}

/**
 * Deletes an agent — see `service.ts`'s `deleteAgent`. `parentAgentId` is optional and only passed
 * when the agent being deleted is itself a subagent (`agent-form.tsx`'s own `isSubagent`/
 * `parentAgentId` check): it additionally invalidates the parent's subagent-edge list/candidates so
 * the deleted agent disappears from both the compact `subagents-panel.tsx` right rail AND the full
 * `subagents-view.tsx` list the next time either is viewed — those live under a different key
 * factory (`subagentKeys`, `agents/subagents/api/queries.ts`) than this agent's own `agentKeys`,
 * so both need explicit invalidation; neither refetches on its own just because the child agent row
 * itself was removed from `agentKeys.list`.
 */
export function useDeleteAgent(envId: string, agentId: string, parentAgentId?: string | null) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: () => deleteAgent(envId, agentId),
    onSuccess: () => {
      queryClient.removeQueries({ queryKey: agentKeys.detail(envId, agentId) });
      queryClient.invalidateQueries({ queryKey: agentKeys.list(envId) });
      if (parentAgentId) {
        queryClient.invalidateQueries({ queryKey: subagentKeys.list(envId, parentAgentId) });
        queryClient.invalidateQueries({ queryKey: subagentKeys.candidates(envId, parentAgentId) });
      }
    }
  });
}

/** Replaces `agentId`'s full set of granted tools — see `service.ts`'s `replaceAgentToolGrants`. */
export function useReplaceAgentToolGrants(envId: string, agentId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (grants: ToolGrantWriteRequest[]) => replaceAgentToolGrants(envId, agentId, grants),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: agentToolGrantKeys.list(envId, agentId) });
      queryClient.invalidateQueries({ queryKey: agentToolGrantKeys.candidates(envId, agentId) });
      // Relations live in agent.yaml: the write moves the agent's version (sourceBlobSha).
      queryClient.invalidateQueries({ queryKey: agentKeys.detail(envId, agentId) });
    }
  });
}

/** Replaces `agentId`'s full set of linked knowledge bases — see `service.ts`'s `replaceAgentKnowledgeBaseLinks`. */
export function useReplaceAgentKnowledgeBaseLinks(envId: string, agentId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (links: KnowledgeBaseLinkWriteRequest[]) =>
      replaceAgentKnowledgeBaseLinks(envId, agentId, links),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: agentKnowledgeBaseLinkKeys.list(envId, agentId) });
      queryClient.invalidateQueries({
        queryKey: agentKnowledgeBaseLinkKeys.candidates(envId, agentId)
      });
      // Relations live in agent.yaml: the write moves the agent's version (sourceBlobSha).
      queryClient.invalidateQueries({ queryKey: agentKeys.detail(envId, agentId) });
    }
  });
}
