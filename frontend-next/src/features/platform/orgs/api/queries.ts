import { queryOptions } from '@tanstack/react-query';
import { getOrganization, getOrganizations } from './service';

export const orgKeys = {
  all: ['orgs'] as const,
  list: () => [...orgKeys.all, 'list'] as const,
  detail: (orgId: string) => [...orgKeys.all, 'detail', orgId] as const
};

export const organizationsQueryOptions = () =>
  queryOptions({
    queryKey: orgKeys.list(),
    queryFn: () => getOrganizations()
  });

export const organizationQueryOptions = (orgId: string) =>
  queryOptions({
    queryKey: orgKeys.detail(orgId),
    queryFn: () => getOrganization(orgId)
  });
