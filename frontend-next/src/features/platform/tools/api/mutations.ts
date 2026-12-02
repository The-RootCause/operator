'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import {
  createTool,
  deleteTool,
  saveTool,
  testRunTool,
  type CreateToolInput,
  type SaveToolInput
} from './service';
import { toolKeys } from './queries';
import type { ToolTestRunRequest } from '@/types/platform';

export function useCreateTool(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: CreateToolInput) => createTool(envId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: toolKeys.list(envId) });
    }
  });
}

export function useSaveTool(envId: string, toolId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: SaveToolInput) => saveTool(envId, toolId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: toolKeys.list(envId) });
      queryClient.invalidateQueries({ queryKey: toolKeys.detail(envId, toolId) });
    }
  });
}

/**
 * Deletes a tool — see `service.ts`'s `deleteTool`. Mirrors `agents/api/mutations.ts`'s
 * `useDeleteAgent`, with one deliberate difference: this does NOT `removeQueries` the detail key.
 * `useDeleteAgent` can safely evict `agentKeys.detail` in `onSuccess` because nothing in
 * `agent-form.tsx`'s own tree holds a live `useQuery` subscribed to that exact key (the loaded
 * `Agent` arrives as a prop from its parent page). The tool editor (`tool-editor/use-tool-editor-form.ts`) is different — it calls
 * `useQuery(toolQueryOptions(envId, toolId))` directly, and that observer is still mounted/active
 * at the moment this mutation's `onSuccess` runs (before `use-tool-editor-form.ts`'s own `onSuccess`
 * even calls `router.push`, since TanStack Query runs this hook's `onSuccess` first). Evicting the
 * cache while that observer is still live raced it into refetching the just-deleted tool, which
 * 404s and throws React Query's own "Query data cannot be undefined" invariant — a reproducible
 * pair of console errors (plus the fetch's own 404 network error), not present with a
 * bare `invalidateQueries`-skip. The route is being left either way, so there's nothing to gain from
 * proactively touching `toolKeys.detail` here — unmounting on navigation already stops that observer
 * on its own, with no observer left alive to race.
 */
export function useDeleteTool(envId: string, toolId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: () => deleteTool(envId, toolId),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: toolKeys.list(envId) });
    }
  });
}

/** No cache to invalidate — a test run reads/writes nothing persisted, just executes once. */
export function useTestRunTool() {
  return useMutation({
    mutationFn: (input: ToolTestRunRequest) => testRunTool(input)
  });
}
