'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { createApiKey, revokeApiKey, type CreateApiKeyInput } from './service';
import { apiKeyKeys } from './queries';

export function useCreateApiKey(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: CreateApiKeyInput) => createApiKey(orgId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: apiKeyKeys.list(orgId) });
    }
  });
}

export function useRevokeApiKey(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (keyId: string) => revokeApiKey(orgId, keyId),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: apiKeyKeys.list(orgId) });
    }
  });
}
