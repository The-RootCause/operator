import { queryOptions } from '@tanstack/react-query';
import { getProject, getProjects } from './service';

export const projectKeys = {
  all: ['projects'] as const,
  list: (orgId: string) => [...projectKeys.all, 'list', orgId] as const,
  detail: (projectId: string) => [...projectKeys.all, 'detail', projectId] as const
};

export const projectsQueryOptions = (orgId: string) =>
  queryOptions({
    queryKey: projectKeys.list(orgId),
    queryFn: () => getProjects(orgId)
  });

export const projectQueryOptions = (projectId: string) =>
  queryOptions({
    queryKey: projectKeys.detail(projectId),
    queryFn: () => getProject(projectId)
  });
