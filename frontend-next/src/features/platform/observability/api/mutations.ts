'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { observabilityKeys } from './queries';
import {
  createObservabilityDestination,
  deleteObservabilityDestination,
  draftTestObservabilityDestination,
  testObservabilityDestination,
  updateObservabilityDestination
} from './service';
import type { ObservabilityDestinationInput, ObservabilityDraftTestInput } from './types';

function useInvalidate(projectId: string) {
  const queryClient = useQueryClient();
  return () => queryClient.invalidateQueries({ queryKey: observabilityKeys.destinations(projectId) });
}

export function useCreateObservabilityDestination(projectId: string) {
  const invalidate = useInvalidate(projectId);
  return useMutation({
    mutationFn: (input: ObservabilityDestinationInput) => createObservabilityDestination(projectId, input),
    onSuccess: invalidate
  });
}

export function useUpdateObservabilityDestination(projectId: string) {
  const invalidate = useInvalidate(projectId);
  return useMutation({
    mutationFn: ({ id, input }: { id: string; input: ObservabilityDestinationInput }) =>
      updateObservabilityDestination(projectId, id, input),
    onSuccess: invalidate
  });
}

/** Saved destination's test: also refreshes the list (the row's `lastTest` changed). */
export function useTestObservabilityDestination(projectId: string) {
  const invalidate = useInvalidate(projectId);
  return useMutation({ mutationFn: (id: string) => testObservabilityDestination(projectId, id), onSettled: invalidate });
}

export function useDraftTestObservabilityDestination(projectId: string) {
  return useMutation({ mutationFn: (input: ObservabilityDraftTestInput) => draftTestObservabilityDestination(projectId, input) });
}

export function useDeleteObservabilityDestination(projectId: string) {
  const invalidate = useInvalidate(projectId);
  return useMutation({ mutationFn: (id: string) => deleteObservabilityDestination(projectId, id), onSuccess: invalidate });
}
