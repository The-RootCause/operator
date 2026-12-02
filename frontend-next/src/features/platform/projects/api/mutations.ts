'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { createProject, reregisterGitWebhook, type CreateProjectInput } from './service';
import { projectKeys } from './queries';

export function useCreateProject(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: CreateProjectInput) => createProject(orgId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: projectKeys.list(orgId) });
    }
  });
}

/** Re-registers the project's Gitea/GitLab push webhook; the outcome is in the result body. */
export function useReregisterGitWebhook(projectId: string) {
  return useMutation({ mutationFn: () => reregisterGitWebhook(projectId) });
}
