import { queryOptions } from '@tanstack/react-query';
import { getToolCallHistory } from './service';
import type { ToolCallHistoryFilters } from './types';

export const toolCallHistoryKeys = {
  all: ['tool-call-history'] as const,
  list: (envId: string, filters: ToolCallHistoryFilters) =>
    [...toolCallHistoryKeys.all, 'list', envId, filters] as const
};

export const toolCallHistoryQueryOptions = (envId: string, filters: ToolCallHistoryFilters = {}) =>
  queryOptions({
    queryKey: toolCallHistoryKeys.list(envId, filters),
    queryFn: () => getToolCallHistory(envId, filters)
  });
