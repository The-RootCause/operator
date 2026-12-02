import { queryOptions } from '@tanstack/react-query';
import { getStateSuggestions, getStateVariables } from './service';

export const stateVariableKeys = {
  all: ['state-variables'] as const,
  list: (envId: string) => [...stateVariableKeys.all, 'list', envId] as const,
  suggestions: (envId: string) => [...stateVariableKeys.all, 'suggestions', envId] as const
};

/**
 * `retry: false` — deliberately doesn't retry a failure, since a 404 (endpoint not deployed yet on
 * this backend) is an expected, non-transient state today, not a flaky network error worth
 * retrying. See `service.ts`'s header comment.
 */
export const stateVariablesQueryOptions = (envId: string) =>
  queryOptions({
    queryKey: stateVariableKeys.list(envId),
    queryFn: () => getStateVariables(envId),
    retry: false
  });

/** Keys detected from observed initial state. `retry: false` for the same reason as above — the
 * card that consumes this simply hides itself when the endpoint 404s or fails. */
export const stateSuggestionsQueryOptions = (envId: string) =>
  queryOptions({
    queryKey: stateVariableKeys.suggestions(envId),
    queryFn: () => getStateSuggestions(envId),
    retry: false
  });
