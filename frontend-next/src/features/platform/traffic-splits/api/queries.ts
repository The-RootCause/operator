import { queryOptions } from '@tanstack/react-query';
import { getTrafficSplits } from './service';

export const trafficSplitKeys = {
  all: ['traffic-splits'] as const,
  list: (envId: string) => [...trafficSplitKeys.all, 'list', envId] as const
};

export const trafficSplitsQueryOptions = (envId: string) =>
  queryOptions({
    queryKey: trafficSplitKeys.list(envId),
    queryFn: () => getTrafficSplits(envId)
  });
