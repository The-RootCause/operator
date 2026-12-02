'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import {
  createApiKey,
  createModelConfig,
  deleteModelConfig,
  testModelConnection,
  updateModelConfig,
  type CreateApiKeyInput,
  type SaveModelConfigInput,
  type TestConnectionInput
} from './service';
import { modelConfigKeys } from './queries';

export function useCreateModelConfig(projectId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: SaveModelConfigInput) => createModelConfig(projectId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: modelConfigKeys.list(projectId) });
    }
  });
}

export function useUpdateModelConfig(projectId: string, id: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: SaveModelConfigInput) => updateModelConfig(projectId, id, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: modelConfigKeys.list(projectId) });
      queryClient.invalidateQueries({ queryKey: modelConfigKeys.detail(projectId, id) });
    }
  });
}

export function useDeleteModelConfig(projectId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (id: string) => deleteModelConfig(projectId, id),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: modelConfigKeys.list(projectId) });
    }
  });
}

export function useTestModelConnection() {
  return useMutation({
    mutationFn: (input: TestConnectionInput) => testModelConnection(input)
  });
}

export function useCreateApiKey(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: CreateApiKeyInput) => createApiKey(orgId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['api-keys', 'list', orgId] });
    }
  });
}
