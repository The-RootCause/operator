'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { skillKeys } from './queries';
import {
  createSkill,
  deleteSkill,
  saveSkill,
  type SaveSkillInput,
  type SkillWriteRequest
} from './service';

export function useCreateSkill(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (request: SkillWriteRequest) => createSkill(envId, request),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: skillKeys.list(envId) })
  });
}

/** Also refreshes the per-agent views and tool gaps — both derive from the skill's allowed tools. */
export function useSaveSkill(envId: string, skillId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: SaveSkillInput) => saveSkill(envId, skillId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: skillKeys.list(envId) });
      queryClient.invalidateQueries({ queryKey: skillKeys.detail(envId, skillId) });
      queryClient.invalidateQueries({ queryKey: skillKeys.toolGaps(envId, skillId) });
      queryClient.invalidateQueries({ queryKey: [...skillKeys.all, 'agent', envId] });
    }
  });
}

/** Doesn't evict the detail key — the editor's live observer would refetch a 404 (see `useDeleteTool`). */
export function useDeleteSkill(envId: string, skillId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: () => deleteSkill(envId, skillId),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: skillKeys.list(envId) });
      queryClient.invalidateQueries({ queryKey: [...skillKeys.all, 'agent', envId] });
    }
  });
}
