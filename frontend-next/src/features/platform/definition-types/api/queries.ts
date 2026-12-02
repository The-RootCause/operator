import { queryOptions } from '@tanstack/react-query';
import { getDefinitionTypes } from './service';

export const definitionTypeKeys = {
  all: ['definition-types'] as const
};

/** A static registry on the backend — cached for the session. Callers fall back to a static list. */
export const definitionTypesQueryOptions = () =>
  queryOptions({
    queryKey: definitionTypeKeys.all,
    queryFn: getDefinitionTypes,
    staleTime: 60 * 60 * 1000,
    gcTime: Infinity,
    retry: false
  });
