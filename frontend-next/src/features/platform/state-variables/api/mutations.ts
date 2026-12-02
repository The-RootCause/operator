'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import {
  createStateVariable,
  declareStateSuggestion,
  deleteStateVariable,
  dismissStateSuggestion,
  updateStateVariable,
  type DeclareStateSuggestionInput,
  type StateVariableInput
} from './service';
import { stateVariableKeys } from './queries';

export function useCreateStateVariable(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: StateVariableInput) => createStateVariable(envId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: stateVariableKeys.list(envId) });
      // A declaration made by hand (or removed) changes which observed keys count as suggestions.
      queryClient.invalidateQueries({ queryKey: stateVariableKeys.suggestions(envId) });
    }
  });
}

export function useUpdateStateVariable(envId: string, id: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: StateVariableInput) => updateStateVariable(envId, id, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: stateVariableKeys.list(envId) });
    }
  });
}

export function useDeleteStateVariable(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (id: string) => deleteStateVariable(envId, id),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: stateVariableKeys.list(envId) });
      // A declaration made by hand (or removed) changes which observed keys count as suggestions.
      queryClient.invalidateQueries({ queryKey: stateVariableKeys.suggestions(envId) });
    }
  });
}

export function useDeclareStateSuggestion(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ key, input }: { key: string; input?: DeclareStateSuggestionInput }) =>
      declareStateSuggestion(envId, key, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: stateVariableKeys.list(envId) });
      queryClient.invalidateQueries({ queryKey: stateVariableKeys.suggestions(envId) });
    }
  });
}

export function useDismissStateSuggestion(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (key: string) => dismissStateSuggestion(envId, key),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: stateVariableKeys.suggestions(envId) });
    }
  });
}
