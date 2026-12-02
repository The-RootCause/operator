'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { handoffKeys } from './queries';
import { agentKeys } from '@/features/platform/agents/api/queries';
import {
  createHandoffIntegration,
  deleteHandoffIntegration,
  rotateHandoffSecret,
  testHandoffIntegration,
  updateAgentHandoffSettings,
  updateHandoffIntegration
} from './service';
import type { HandoffIntegrationInput } from './types';

function useInvalidate(projectId: string) {
  const queryClient = useQueryClient();
  return () => queryClient.invalidateQueries({ queryKey: handoffKeys.integrations(projectId) });
}

export function useCreateHandoffIntegration(projectId: string) {
  const invalidate = useInvalidate(projectId);
  return useMutation({
    mutationFn: (input: HandoffIntegrationInput) => createHandoffIntegration(projectId, input),
    onSuccess: invalidate
  });
}

export function useUpdateHandoffIntegration(projectId: string) {
  const invalidate = useInvalidate(projectId);
  return useMutation({
    mutationFn: ({ id, input }: { id: string; input: HandoffIntegrationInput }) =>
      updateHandoffIntegration(projectId, id, input),
    onSuccess: invalidate
  });
}

export function useRotateHandoffSecret(projectId: string) {
  const invalidate = useInvalidate(projectId);
  return useMutation({ mutationFn: (id: string) => rotateHandoffSecret(projectId, id), onSuccess: invalidate });
}

export function useTestHandoffIntegration(projectId: string) {
  return useMutation({ mutationFn: (id: string) => testHandoffIntegration(projectId, id) });
}

export function useDeleteHandoffIntegration(projectId: string) {
  const invalidate = useInvalidate(projectId);
  return useMutation({ mutationFn: (id: string) => deleteHandoffIntegration(projectId, id), onSuccess: invalidate });
}

export function useUpdateAgentHandoffSettings(envId: string, agentId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (allow: boolean) => updateAgentHandoffSettings(envId, agentId, allow),
    onSuccess: (data) => {
      queryClient.setQueryData(handoffKeys.agentSettings(envId, agentId), data);
      // agent.yaml `allow_human_handoff`: the write moves the agent's version (sourceBlobSha).
      queryClient.invalidateQueries({ queryKey: agentKeys.detail(envId, agentId) });
    }
  });
}
