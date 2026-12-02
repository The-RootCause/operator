'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { runtimeApiKeyKeys } from './queries';
import { createRuntimeApiKey, revokeRuntimeApiKey } from './service';

export function useCreateRuntimeApiKey(projectId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (name: string) => createRuntimeApiKey(projectId, name),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: runtimeApiKeyKeys.list(projectId) })
  });
}

export function useRevokeRuntimeApiKey(projectId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (keyId: string) => revokeRuntimeApiKey(projectId, keyId),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: runtimeApiKeyKeys.list(projectId) })
  });
}
