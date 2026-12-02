import { queryOptions } from '@tanstack/react-query';
import type { ConnectionType } from '../types';
import {
  getCatalog,
  getConnections,
  getKnowledgeBaseOptions,
  getModelConfigOptions,
  getModelConnection,
  getModelConnectionDeleteImpact,
  getProviderSchema,
  getReranker,
  getRerankerModels,
  getSecretOptions,
  getVectorDb,
  getVectorDbCollectionNames,
  getVectorDbFields
} from './service';

export const connectionKeys = {
  all: ['connections'] as const,
  list: (projectId: string, type?: ConnectionType) => [...connectionKeys.all, 'list', projectId, type ?? 'ALL'] as const,
  catalog: (projectId: string, type?: ConnectionType) => [...connectionKeys.all, 'catalog', projectId, type ?? 'ALL'] as const,
  modelConnection: (id: string) => [...connectionKeys.all, 'model-connection', id] as const,
  modelConnectionDeleteImpact: (id: string) => [...connectionKeys.all, 'model-connection', id, 'delete-impact'] as const,
  reranker: (id: string) => [...connectionKeys.all, 'reranker', id] as const,
  rerankerModels: (provider: string) => [...connectionKeys.all, 'reranker-models', provider] as const,
  vectorDb: (id: string) => [...connectionKeys.all, 'vector-db', id] as const,
  vectorDbFields: (projectId: string, provider: string) => [...connectionKeys.all, 'vector-db-fields', projectId, provider] as const,
  vectorDbCollectionNames: (projectId: string, provider: string, collection: string, separate: boolean) =>
    [...connectionKeys.all, 'vector-db-collection-names', projectId, provider, collection, separate] as const,
  modelConfigOptions: (projectId: string) => [...connectionKeys.all, 'model-config-options', projectId] as const,
  knowledgeBaseOptions: (projectId: string) => [...connectionKeys.all, 'kb-options', projectId] as const,
  providerSchema: (projectId: string, type: ConnectionType, provider: string) =>
    [...connectionKeys.all, 'provider-schema', projectId, type, provider] as const,
  secretOptions: (projectId: string) => [...connectionKeys.all, 'secret-options', projectId] as const
};

export const connectionsQueryOptions = (projectId: string, type?: ConnectionType) =>
  queryOptions({ queryKey: connectionKeys.list(projectId, type), queryFn: () => getConnections(projectId, type) });

export const connectionCatalogQueryOptions = (projectId: string, type?: ConnectionType) =>
  queryOptions({ queryKey: connectionKeys.catalog(projectId, type), queryFn: () => getCatalog(projectId, type), staleTime: 5 * 60_000 });

export const modelConnectionQueryOptions = (id: string) =>
  queryOptions({ queryKey: connectionKeys.modelConnection(id), queryFn: () => getModelConnection(id) });

/** Always fetched fresh (staleTime 0): it names what happens to the project defaults right now. */
export const modelConnectionDeleteImpactQueryOptions = (id: string) =>
  queryOptions({ queryKey: connectionKeys.modelConnectionDeleteImpact(id), queryFn: () => getModelConnectionDeleteImpact(id), staleTime: 0 });

export const rerankerQueryOptions = (id: string) =>
  queryOptions({ queryKey: connectionKeys.reranker(id), queryFn: () => getReranker(id) });

export const rerankerModelsQueryOptions = (provider: string) =>
  queryOptions({ queryKey: connectionKeys.rerankerModels(provider), queryFn: () => getRerankerModels(provider), staleTime: Infinity });

export const vectorDbQueryOptions = (id: string) =>
  queryOptions({ queryKey: connectionKeys.vectorDb(id), queryFn: () => getVectorDb(id) });

export const vectorDbFieldsQueryOptions = (projectId: string, provider: string) =>
  queryOptions({
    queryKey: connectionKeys.vectorDbFields(projectId, provider),
    queryFn: () => getVectorDbFields(projectId, provider),
    staleTime: Infinity
  });

export const vectorDbCollectionNamesQueryOptions = (projectId: string, provider: string, collection: string, separate: boolean) =>
  queryOptions({
    queryKey: connectionKeys.vectorDbCollectionNames(projectId, provider, collection, separate),
    queryFn: () => getVectorDbCollectionNames(projectId, provider, collection, separate),
    staleTime: 60_000
  });

export const modelConfigOptionsQueryOptions = (projectId: string) =>
  queryOptions({ queryKey: connectionKeys.modelConfigOptions(projectId), queryFn: () => getModelConfigOptions(projectId) });

export const knowledgeBaseOptionsQueryOptions = (projectId: string) =>
  queryOptions({ queryKey: connectionKeys.knowledgeBaseOptions(projectId), queryFn: () => getKnowledgeBaseOptions(projectId) });

export const secretOptionsQueryOptions = (projectId: string) =>
  queryOptions({ queryKey: connectionKeys.secretOptions(projectId), queryFn: () => getSecretOptions(projectId) });

/** Generic connection-field schema for any provider (see `getProviderSchema`). Use this, not catalog `fields`. */
export const providerSchemaQueryOptions = (projectId: string, type: ConnectionType, provider: string) =>
  queryOptions({
    queryKey: connectionKeys.providerSchema(projectId, type, provider),
    queryFn: () => getProviderSchema(projectId, type, provider),
    staleTime: Infinity
  });
