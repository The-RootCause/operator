'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { createTrafficSplit, deleteTrafficSplit, updateTrafficSplit } from './service';
import { trafficSplitKeys } from './queries';
import type { TrafficSplitInput } from '@/types/platform';

export function useCreateTrafficSplit(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: TrafficSplitInput) => createTrafficSplit(envId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: trafficSplitKeys.list(envId) });
    }
  });
}

/** `input` must be the FULL object — see `TrafficSplitInput`'s comment — so a toggle-enabled call must resend the row's own `targetEnvironmentId`/`percentage` alongside the flipped `enabled`. */
export function useUpdateTrafficSplit(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ splitId, input }: { splitId: string; input: TrafficSplitInput }) =>
      updateTrafficSplit(envId, splitId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: trafficSplitKeys.list(envId) });
    }
  });
}

export function useDeleteTrafficSplit(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (splitId: string) => deleteTrafficSplit(envId, splitId),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: trafficSplitKeys.list(envId) });
    }
  });
}
