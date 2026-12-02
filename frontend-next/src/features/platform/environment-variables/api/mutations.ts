'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import {
  createEnvironmentVariable,
  deleteEnvironmentVariable,
  updateEnvironmentVariable,
  type CreateEnvironmentVariableInput,
  type UpdateEnvironmentVariableInput
} from './service';
import { environmentVariableKeys } from './queries';

export function useCreateEnvironmentVariable(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: CreateEnvironmentVariableInput) => createEnvironmentVariable(envId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: environmentVariableKeys.list(envId) });
    }
  });
}

export function useUpdateEnvironmentVariable(envId: string, variableId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: UpdateEnvironmentVariableInput) => updateEnvironmentVariable(envId, variableId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: environmentVariableKeys.list(envId) });
    }
  });
}

export function useDeleteEnvironmentVariable(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (variableId: string) => deleteEnvironmentVariable(envId, variableId),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: environmentVariableKeys.list(envId) });
    }
  });
}
