'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import type { ModelConnectionPayload, RerankerPayload, VectorDbPayload } from '../types';
import { connectionKeys } from './queries';
import {
  createModelConnection,
  createReranker,
  createVectorDb,
  deleteModelConnection,
  deleteReranker,
  deleteVectorDb,
  discoverModels,
  testModelConnection,
  testReranker,
  testVectorDb,
  updateModelConnection,
  updateReranker,
  updateVectorDb,
  verifyModelCredentials,
  verifyRerankerCredentials,
  type ModelCredentialRequest,
  type RerankerVerifyRequest,
  type ModelTestRequest,
  type RerankerTestRequest,
  type VectorDbTestRequest
} from './service';

/** Saves invalidate every connections query (list, catalog "Connected" badges, details). */
function useInvalidateConnections() {
  const qc = useQueryClient();
  return () => qc.invalidateQueries({ queryKey: connectionKeys.all });
}

/**
 * Deletes drop the deleted connection's detail queries (detail, delete-impact) from the cache
 * BEFORE invalidating the rest: invalidating them refetched the gone connection once (404).
 */
function useForgetDeleted(detailKey: (id: string) => readonly unknown[]) {
  const qc = useQueryClient();
  return async (_: unknown, id: string) => {
    await qc.cancelQueries({ queryKey: detailKey(id) });
    qc.removeQueries({ queryKey: detailKey(id) });
    await qc.invalidateQueries({ queryKey: connectionKeys.all });
  };
}

// ---- language models ---------------------------------------------------------------------------

export function useVerifyModelCredentials(projectId: string) {
  return useMutation({ mutationFn: (body: ModelCredentialRequest) => verifyModelCredentials(projectId, body) });
}

export function useDiscoverModels(projectId: string) {
  return useMutation({ mutationFn: (body: ModelCredentialRequest) => discoverModels(projectId, body) });
}

export function useTestModelConnection(projectId: string) {
  return useMutation({ mutationFn: (body: ModelTestRequest) => testModelConnection(projectId, body) });
}

export function useSaveModelConnection(projectId: string, connectionId?: string) {
  const invalidate = useInvalidateConnections();
  return useMutation({
    mutationFn: (body: ModelConnectionPayload) =>
      connectionId ? updateModelConnection(connectionId, body) : createModelConnection(projectId, body),
    onSuccess: invalidate
  });
}

export function useDeleteModelConnection() {
  const forget = useForgetDeleted(connectionKeys.modelConnection);
  return useMutation({ mutationFn: (id: string) => deleteModelConnection(id), onSuccess: forget });
}

// ---- rerankers ---------------------------------------------------------------------------------

export function useVerifyRerankerCredentials(projectId: string) {
  return useMutation({ mutationFn: (body: RerankerVerifyRequest) => verifyRerankerCredentials(projectId, body) });
}

export function useTestReranker(projectId: string) {
  return useMutation({ mutationFn: (body: RerankerTestRequest) => testReranker(projectId, body) });
}

export function useSaveReranker(projectId: string, connectionId?: string) {
  const invalidate = useInvalidateConnections();
  return useMutation({
    mutationFn: (body: RerankerPayload) => (connectionId ? updateReranker(connectionId, body) : createReranker(projectId, body)),
    onSuccess: invalidate
  });
}

export function useDeleteReranker() {
  const forget = useForgetDeleted(connectionKeys.reranker);
  return useMutation({ mutationFn: (id: string) => deleteReranker(id), onSuccess: forget });
}

// ---- vector databases --------------------------------------------------------------------------

export function useTestVectorDb(projectId: string) {
  return useMutation({ mutationFn: (body: VectorDbTestRequest) => testVectorDb(projectId, body) });
}

export function useSaveVectorDb(projectId: string, connectionId?: string) {
  const invalidate = useInvalidateConnections();
  return useMutation({
    mutationFn: (body: VectorDbPayload) => (connectionId ? updateVectorDb(connectionId, body) : createVectorDb(projectId, body)),
    onSuccess: invalidate
  });
}

export function useDeleteVectorDb() {
  const forget = useForgetDeleted(connectionKeys.vectorDb);
  return useMutation({ mutationFn: (id: string) => deleteVectorDb(id), onSuccess: forget });
}
