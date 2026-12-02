import { queryOptions } from '@tanstack/react-query';
import { getWebhooks } from './service';

export const webhookKeys = {
  all: ['webhooks'] as const,
  list: (envId: string) => [...webhookKeys.all, 'list', envId] as const
};

export const webhooksQueryOptions = (envId: string) =>
  queryOptions({
    queryKey: webhookKeys.list(envId),
    queryFn: () => getWebhooks(envId)
  });
