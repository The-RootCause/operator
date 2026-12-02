import type { Project } from '@/types/platform';

/**
 * Only Gitea/GitLab projects with a repo get an API-registered push webhook (a GitHub project's
 * webhook belongs to the GitHub App; a gitless project has no repo). Mirrors the backend's
 * `GitWebhookRegistrationService.supportsHookRegistration`.
 */
export function supportsWebhookReregistration(
  project: Pick<Project, 'gitProvider' | 'githubRepoOwner' | 'githubRepoName'>
): boolean {
  return (
    (project.gitProvider === 'GITEA' || project.gitProvider === 'GITLAB') &&
    !!project.githubRepoOwner &&
    !!project.githubRepoName
  );
}
