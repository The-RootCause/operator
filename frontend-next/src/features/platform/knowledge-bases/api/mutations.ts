'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import {
  batchCreateKbSources,
  createEnvironmentKnowledgeBase,
  createKbSource,
  deleteKbSource,
  reindexKnowledgeBase,
  saveKnowledgeBase,
  testQueryEnvironmentKnowledgeBases,
  updateKbSource,
  uploadKbSource,
  type KbSourceInput,
  type SaveKnowledgeBaseInput
} from './service';
import { knowledgeBaseKeys } from './queries';

/**
 * Shared `mutationKey` prefix for anything that causes the backend to (re)embed the environment's
 * knowledge base — `useReindexKnowledgeBase`'s manual "Force refresh" and `useSaveKnowledgeBase`'s
 * embedding-model/chunking-config-changing saves both land here. The workspace page polls this key
 * via `useIsMutating` to render a "Reindexing" pill instead of trying to track a server-persisted
 * "in progress" status that doesn't exist yet.
 */
export const kbReindexingMutationKey = (envId: string, kbId: string) => ['knowledge-bases', 'reindexing', envId, kbId] as const;

/**
 * The explicit "create this environment's knowledge base" action (`POST .../knowledge-bases`). The
 * only way a knowledge base comes into existence — reading one never creates it.
 */
export function useCreateEnvironmentKnowledgeBase(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input?: { name?: string; embeddingModelConfigId?: string | null }) =>
      createEnvironmentKnowledgeBase(envId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: knowledgeBaseKeys.env(envId) });
    }
  });
}

export function useReindexKnowledgeBase(envId: string, kbId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationKey: kbReindexingMutationKey(envId, kbId),
    mutationFn: () => reindexKnowledgeBase(envId, kbId),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: knowledgeBaseKeys.env(envId) });
    }
  });
}

export function useSaveKnowledgeBase(envId: string, kbId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    // Tagged with the same key `useReindexKnowledgeBase` uses — see `kbReindexingMutationKey`'s
    // comment. Every save (not just reindex-triggering ones) is tagged; a no-op save is a fast
    // network call so the "Reindexing" pill this drives just flashes briefly for those, which reads
    // fine in practice and avoids inventing a fake "did this actually trigger reindex" signal
    // client-side ahead of the real backend response shape landing.
    mutationKey: kbReindexingMutationKey(envId, kbId),
    mutationFn: (input: SaveKnowledgeBaseInput) => saveKnowledgeBase(envId, kbId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: knowledgeBaseKeys.env(envId) });
    }
  });
}

export function useCreateKbSource(envId: string, kbId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: KbSourceInput) => createKbSource(kbId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: knowledgeBaseKeys.env(envId) });
    }
  });
}

export function useUpdateKbSource(envId: string, kbId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ sourceId, input }: { sourceId: string; input: KbSourceInput }) => updateKbSource(kbId, sourceId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: knowledgeBaseKeys.env(envId) });
    }
  });
}

export function useDeleteKbSource(envId: string, kbId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (sourceId: string) => deleteKbSource(kbId, sourceId),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: knowledgeBaseKeys.env(envId) });
    }
  });
}

/** Batch URL-source add — see `service.ts`'s `batchCreateKbSources` header comment. */
export function useBatchCreateKbSources(envId: string, kbId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (urls: string[]) => batchCreateKbSources(kbId, urls),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: knowledgeBaseKeys.env(envId) });
    }
  });
}

/**
 * The "Import" mode of the Add-content modal — see `service.ts`'s `uploadKbSource` header comment
 * for the multipart contract this is built against. `variables` carries the file plus an optional
 * per-call `onProgress`, so the Import pane can drive one of these per file it's uploading
 * concurrently (antd `Upload`'s own `fileList` already tracks each file's independent state; this
 * mutation doesn't need to, it just needs to invalidate the workspace query once any file lands).
 */
export function useUploadKbSource(envId: string, kbId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ file, onProgress }: { file: File; onProgress?: (percent: number) => void }) => uploadKbSource(kbId, file, onProgress),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: knowledgeBaseKeys.env(envId) });
    }
  });
}

/**
 * The environment-wide "test as chat" query — see `service.ts`'s `testQueryEnvironmentKnowledgeBases`
 * header comment. This is the retrieval-testing feature's only entry point now (it tests across
 * every published KB in the environment — which, per the single-KB-per-environment model, is just
 * "this environment's one KB").
 */
export function useTestQueryEnvironmentKnowledgeBases(envId: string) {
  return useMutation({
    mutationFn: ({ query, maxResults }: { query: string; maxResults?: number }) => testQueryEnvironmentKnowledgeBases(envId, query, maxResults)
  });
}
