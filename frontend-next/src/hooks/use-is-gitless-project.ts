'use client';

import { projectQueryOptions } from '@/features/platform/projects/api/queries';
import { useQuery } from '@tanstack/react-query';

/**
 * `true` when the project has no repository connected (built-in versioning — saves are plain
 * writes, not commits), `false` when it's repo-backed, `undefined` while loading. Same rule as
 * `merge-view.tsx`'s `isGitless`. Lets editor copy say "Saves to main" instead of claiming a
 * commit that never happens.
 */
export function useIsGitlessProject(projectId: string): boolean | undefined {
  const { data: project } = useQuery(projectQueryOptions(projectId));
  if (!project) return undefined;
  return !project.githubRepoOwner || !project.githubRepoName;
}
