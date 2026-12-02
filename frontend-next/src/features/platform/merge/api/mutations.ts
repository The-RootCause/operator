'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { mergeEnvironment, resolveConflict, type MergeInput } from './service';
import { mergeKeys } from './queries';
import type { GitlessFieldChoiceInput } from './types';

export function useMergeEnvironment(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: MergeInput) => mergeEnvironment(envId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: mergeKeys.conflicts(envId) });
    }
  });
}

export function useResolveConflict(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({
      conflictId,
      resolutionStrategy,
      fields
    }: {
      conflictId: string;
      resolutionStrategy: string;
      fields?: GitlessFieldChoiceInput[];
    }) => resolveConflict(conflictId, resolutionStrategy, fields),
    onSuccess: () => {
      // A gitless resolution changes what the merge will do — refresh the preview too, not just
      // the conflicts list.
      queryClient.invalidateQueries({ queryKey: mergeKeys.all });
      queryClient.invalidateQueries({ queryKey: mergeKeys.conflicts(envId) });
    }
  });
}
