'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { environmentKeys } from './queries';
import { createEnvironment, deleteEnvironment, updateEnvironment, type CreateEnvironmentInput, type UpdateEnvironmentInput } from './service';

export function useCreateEnvironment(projectId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: CreateEnvironmentInput) => createEnvironment(projectId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: environmentKeys.list(projectId) });
    }
  });
}

/** Sets or clears the environment's main/entry agent — backs the overview page's "Set main agent" picker. */
export function useSetMainAgent(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: UpdateEnvironmentInput) => updateEnvironment(envId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: environmentKeys.detail(envId) });
    }
  });
}

/**
 * Marks the environment protected or open (ADMIN). Refreshes its detail and the project's
 * environment list, which both carry `isProtected`.
 */
export function useSetEnvironmentProtected(projectId: string, envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (isProtected: boolean) => updateEnvironment(envId, { isProtected }),
    onSuccess: (updated) => {
      queryClient.setQueryData(environmentKeys.detail(envId), updated);
      void queryClient.invalidateQueries({ queryKey: environmentKeys.list(projectId) });
    }
  });
}

/** Deletes a non-default environment and refreshes the project's environment list. */
export function useDeleteEnvironment(projectId: string, envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (confirmForks: boolean) => deleteEnvironment(envId, confirmForks),
    onSuccess: () => {
      queryClient.removeQueries({ queryKey: environmentKeys.detail(envId) });
      void queryClient.invalidateQueries({ queryKey: environmentKeys.list(projectId) });
    }
  });
}
