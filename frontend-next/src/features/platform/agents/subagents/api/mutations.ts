'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { removeSubagent, upsertSubagent, type SubagentEdgeFlags } from './service';
import { subagentKeys } from './queries';
import { agentKeys } from '../../api/queries';
import type { SubagentEdgeView } from '@/types/platform';

export interface UpsertSubagentInput extends SubagentEdgeFlags {
  childAgentId: string;
  /**
   * Only needed when adding a brand-new edge (not editing an existing one) — lets the optimistic
   * update show the real name/slug immediately instead of a blank row while the request is in
   * flight. Never sent to the server.
   */
  childName?: string;
  childSlug?: string;
}

/**
 * Upserts a subagent edge — used both to add a new subagent (from the candidates list) and to
 * edit an existing edge's flags (from a toggle). Optimistically patches the cached list so a
 * toggle flip feels instant, then reconciles with the server response (or rolls back on error).
 */
export function useUpsertSubagent(envId: string, agentId: string) {
  const queryClient = useQueryClient();
  const listKey = subagentKeys.list(envId, agentId);

  return useMutation({
    mutationFn: ({ childAgentId, childName: _childName, childSlug: _childSlug, ...flags }: UpsertSubagentInput) =>
      upsertSubagent(envId, agentId, childAgentId, flags),
    onMutate: async ({ childAgentId, childName, childSlug, ...flags }) => {
      await queryClient.cancelQueries({ queryKey: listKey });
      const previous = queryClient.getQueryData<SubagentEdgeView[]>(listKey);
      queryClient.setQueryData<SubagentEdgeView[]>(listKey, (current) => {
        if (!current) return current;
        const exists = current.some((edge) => edge.childAgentId === childAgentId);
        if (exists) {
          return current.map((edge) => (edge.childAgentId === childAgentId ? { ...edge, ...flags } : edge));
        }
        return [...current, { childAgentId, childName: childName ?? '', childSlug: childSlug ?? '', ...flags }];
      });
      return { previous };
    },
    onError: (_err, _vars, context) => {
      if (context?.previous) queryClient.setQueryData(listKey, context.previous);
    },
    onSettled: () => {
      queryClient.invalidateQueries({ queryKey: listKey });
      queryClient.invalidateQueries({ queryKey: subagentKeys.candidates(envId, agentId) });
      // Edges live in agent.yaml: a write moves the agent's version (sourceBlobSha) the editor saves against.
      queryClient.invalidateQueries({ queryKey: agentKeys.detail(envId, agentId) });
    }
  });
}

export function useRemoveSubagent(envId: string, agentId: string) {
  const queryClient = useQueryClient();
  const listKey = subagentKeys.list(envId, agentId);

  return useMutation({
    mutationFn: (childAgentId: string) => removeSubagent(envId, agentId, childAgentId),
    onMutate: async (childAgentId: string) => {
      await queryClient.cancelQueries({ queryKey: listKey });
      const previous = queryClient.getQueryData<SubagentEdgeView[]>(listKey);
      queryClient.setQueryData<SubagentEdgeView[]>(listKey, (current) =>
        current?.filter((edge) => edge.childAgentId !== childAgentId)
      );
      return { previous };
    },
    onError: (_err, _vars, context) => {
      if (context?.previous) queryClient.setQueryData(listKey, context.previous);
    },
    onSettled: () => {
      queryClient.invalidateQueries({ queryKey: listKey });
      queryClient.invalidateQueries({ queryKey: subagentKeys.candidates(envId, agentId) });
      // Edges live in agent.yaml: a write moves the agent's version (sourceBlobSha) the editor saves against.
      queryClient.invalidateQueries({ queryKey: agentKeys.detail(envId, agentId) });
    }
  });
}
