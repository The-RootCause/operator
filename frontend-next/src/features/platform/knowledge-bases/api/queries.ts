import { queryOptions } from '@tanstack/react-query';
import { getEnvironmentKnowledgeBase } from './service';

export const knowledgeBaseKeys = {
  all: ['knowledge-bases'] as const,
  /** The environment's one knowledge base, `null` when it has none — see `service.ts`'s `getEnvironmentKnowledgeBase`. */
  env: (envId: string) => [...knowledgeBaseKeys.all, 'env', envId] as const
};

export const environmentKnowledgeBaseQueryOptions = (envId: string) =>
  queryOptions({
    queryKey: knowledgeBaseKeys.env(envId),
    queryFn: () => getEnvironmentKnowledgeBase(envId)
  });
