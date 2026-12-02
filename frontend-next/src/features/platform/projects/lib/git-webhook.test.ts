import { describe, expect, test } from 'bun:test';
import { supportsWebhookReregistration } from './git-webhook';

describe('supportsWebhookReregistration', () => {
  const repo = { githubRepoOwner: 'example-org', githubRepoName: 'agents' };

  test('Gitea and GitLab projects with a repo', () => {
    expect(supportsWebhookReregistration({ gitProvider: 'GITEA', ...repo })).toBe(true);
    expect(supportsWebhookReregistration({ gitProvider: 'GITLAB', ...repo })).toBe(true);
  });

  test('not GitHub, not gitless', () => {
    expect(supportsWebhookReregistration({ gitProvider: 'GITHUB', ...repo })).toBe(false);
    expect(
      supportsWebhookReregistration({
        gitProvider: 'GITEA',
        githubRepoOwner: undefined,
        githubRepoName: undefined
      })
    ).toBe(false);
  });
});
