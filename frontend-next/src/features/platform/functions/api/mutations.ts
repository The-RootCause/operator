'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import type { FunctionRunRequest, FunctionTestRequest } from '@/types/platform';
import { conversationKeys } from '@/features/platform/conversations/api/queries';
import { functionKeys } from './queries';
import {
  createFunction,
  deleteFunction,
  endConversation,
  runFunction,
  saveFunction,
  testFunction,
  type CreateFunctionInput,
  type SaveFunctionInput
} from './service';

export function useCreateFunction(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: CreateFunctionInput) => createFunction(envId, input),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: functionKeys.list(envId) })
  });
}

export function useSaveFunction(envId: string, functionId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: SaveFunctionInput) => saveFunction(envId, functionId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: functionKeys.list(envId) });
      queryClient.invalidateQueries({ queryKey: functionKeys.detail(envId, functionId) });
    }
  });
}

/** Doesn't evict the detail key — the editor's live observer would refetch a 404 (see `useDeleteTool`). */
export function useDeleteFunction(envId: string, functionId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: () => deleteFunction(envId, functionId),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: functionKeys.list(envId) })
  });
}

/** Not stored server-side — nothing to invalidate. */
export function useTestFunction(envId: string) {
  return useMutation({
    mutationFn: (request: FunctionTestRequest) => testFunction(envId, request)
  });
}

export function useRunFunction(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ functionId, request }: { functionId: string; request: FunctionRunRequest }) =>
      runFunction(envId, functionId, request),
    onSuccess: (run, { functionId, request }) => {
      if (run.id) queryClient.setQueryData(functionKeys.run(run.id), run);
      queryClient.invalidateQueries({ queryKey: functionKeys.runs(envId, functionId) });
      queryClient.invalidateQueries({ queryKey: functionKeys.list(envId) });
      if (request.transcriptId) {
        queryClient.invalidateQueries({
          queryKey: functionKeys.conversationRuns(request.transcriptId)
        });
      }
    }
  });
}

export function useEndConversation(conversationId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: () => endConversation(conversationId),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: conversationKeys.timeline(conversationId) });
      queryClient.invalidateQueries({ queryKey: conversationKeys.all });
      queryClient.invalidateQueries({ queryKey: functionKeys.conversationRuns(conversationId) });
    }
  });
}
