// Provider-aware git-forge URL building — a project's `gitProvider` (`GITHUB`/`GITLAB`/`GITEA`,
// see `backend/CLAUDE.md`'s "Per-project provider selection" section) determines both the base
// host and, for a commit link, the URL shape (GitLab's web UI uses `/-/commit/<sha>`; GitHub and
// Gitea both use the plain `/commit/<sha>` convention). Base URLs mirror the backend's own
// `application.yml` defaults (`backend/CLAUDE.md`'s "Config" section): GitLab defaults to the
// real `https://gitlab.com` (this app has no client-side access to a self-hosted
// `GITLAB_BASE_URL` override, so the public default is the only value that can be hardcoded
// correctly here), and Gitea defaults to `http://localhost:23001` — this stack's own seeded local
// Gitea instance, published on that host port specifically so a human can browse it directly (see
// `infra/CLAUDE.md`'s "Gitea" section).
const GITEA_BASE_URL = 'http://localhost:23001';
const GITLAB_BASE_URL = 'https://gitlab.com';
const GITHUB_BASE_URL = 'https://github.com';

export type RepoGitProvider = 'GITHUB' | 'GITLAB' | 'GITEA';

function baseUrlFor(gitProvider: RepoGitProvider): string {
  switch (gitProvider) {
    case 'GITLAB':
      return GITLAB_BASE_URL;
    case 'GITEA':
      return GITEA_BASE_URL;
    case 'GITHUB':
    default:
      return GITHUB_BASE_URL;
  }
}

/** The repo's own browsable root, e.g. `https://github.com/acme/widgets` — `null` when owner/name aren't set yet (no repo linked). */
export function buildRepoUrl(
  gitProvider: RepoGitProvider,
  owner: string | null | undefined,
  repo: string | null | undefined
): string | null {
  if (!owner || !repo) return null;
  return `${baseUrlFor(gitProvider)}/${owner}/${repo}`;
}

/** The project fields these helpers read (a `Project`, or any subset of one). */
export interface ProjectRepoFields {
  gitProvider?: RepoGitProvider | null;
  githubRepoOwner?: string | null;
  githubRepoName?: string | null;
  /** Backend-provided repository web URL — correct for self-hosted hosts too. */
  gitRepoBaseUrl?: string | null;
  gitHostBaseUrl?: string | null;
}

/**
 * The project's browsable repository URL: the backend's `gitRepoBaseUrl` when it sends one (it
 * knows a self-hosted GitLab/Gitea host this app can't), else the client-built `buildRepoUrl`.
 * `null` for a gitless project.
 */
export function projectRepoUrl(project: ProjectRepoFields | null | undefined): string | null {
  if (!project) return null;
  const served = project.gitRepoBaseUrl?.trim().replace(/\/+$/, '');
  if (served) return served;
  return buildRepoUrl(project.gitProvider ?? 'GITHUB', project.githubRepoOwner, project.githubRepoName);
}

/** `buildCommitUrl` on the project's real repository URL (see `projectRepoUrl`). */
export function projectCommitUrl(
  project: ProjectRepoFields | null | undefined,
  commitSha: string
): string | null {
  const repoUrl = projectRepoUrl(project);
  if (!repoUrl) return null;
  return project?.gitProvider === 'GITLAB'
    ? `${repoUrl}/-/commit/${commitSha}`
    : `${repoUrl}/commit/${commitSha}`;
}

/** What `ServiceIcon` / `serviceFromUrlInProject` need to recognise the project's own git host. */
export function projectGitInfo(project: ProjectRepoFields | null | undefined) {
  if (!project) return null;
  return {
    gitProvider: project.gitProvider ?? null,
    repoUrl: projectRepoUrl(project),
    gitRepoBaseUrl: project.gitRepoBaseUrl ?? null,
    gitHostBaseUrl: project.gitHostBaseUrl ?? null
  };
}

/** A specific commit's browsable URL — GitLab's web UI nests commit links under `/-/commit/<sha>`; GitHub and Gitea both use `/commit/<sha>` directly. */
export function buildCommitUrl(
  gitProvider: RepoGitProvider,
  owner: string | null | undefined,
  repo: string | null | undefined,
  commitSha: string
): string | null {
  const repoUrl = buildRepoUrl(gitProvider, owner, repo);
  if (!repoUrl) return null;
  return gitProvider === 'GITLAB' ? `${repoUrl}/-/commit/${commitSha}` : `${repoUrl}/commit/${commitSha}`;
}

/** Human-facing label for a project's git provider — for provider-neutral UI copy (e.g. the merge view) rather than hardcoding "GitHub". */
export function providerLabel(gitProvider: RepoGitProvider | null | undefined): string {
  switch (gitProvider) {
    case 'GITLAB':
      return 'GitLab';
    case 'GITEA':
      return 'Gitea';
    case 'GITHUB':
    default:
      return 'GitHub';
  }
}

/**
 * GitHub's own compare view between two shas (`/compare/{base}...{head}`) — needs no PR/branch to
 * exist, just two commit-ish refs, which makes it the right target for "resolve this conflict on
 * GitHub" (the conflict's `oursSha`/`theirsSha` are real, GitHub already knows both). Deliberately
 * **GitHub-only**: this mirrors `backend/CLAUDE.md`'s own documented scope limitation for the
 * merge/conflict engine (GitHub-only by choice, not an oversight) — GitLab's/Gitea's compare UIs
 * use different URL shapes this codebase hasn't verified, so this returns `null` for any other
 * provider rather than guessing a shape and risking a broken link.
 */
export function buildGithubCompareUrl(
  gitProvider: RepoGitProvider,
  owner: string | null | undefined,
  repo: string | null | undefined,
  baseSha: string | null | undefined,
  headSha: string | null | undefined
): string | null {
  if (gitProvider !== 'GITHUB') return null;
  const repoUrl = buildRepoUrl(gitProvider, owner, repo);
  if (!repoUrl || !baseSha || !headSha) return null;
  return `${repoUrl}/compare/${baseSha}...${headSha}`;
}
