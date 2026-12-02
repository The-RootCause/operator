import { describe, expect, test } from 'bun:test';
import { serviceFromUrlInProject, urlOrigin } from './service-brand';
import { isGitBacked, vcsBrand } from './type-icons';
import {
  projectCommitUrl,
  projectGitInfo,
  projectRepoUrl
} from '@/features/platform/projects/lib/repo-url';

describe('serviceFromUrlInProject (self-hosted git hosts)', () => {
  const gitea = { gitProvider: 'GITEA', repoUrl: 'http://localhost:23001/acme/widgets' };
  const gitlab = { gitProvider: 'GITLAB', repoUrl: 'https://git.acme.internal/platform/agents' };

  test('URL on the project git host → its provider', () => {
    expect(serviceFromUrlInProject('http://localhost:23001/acme/widgets/pulls/3', gitea)).toBe(
      'GITEA'
    );
    expect(
      serviceFromUrlInProject(
        'https://git.acme.internal/platform/agents/-/merge_requests/7',
        gitlab
      )
    ).toBe('GITLAB');
    expect(serviceFromUrlInProject('https://git.acme.internal:443/x', gitlab)).toBe('GITLAB');
  });

  test('other hosts / ports fall back to the generic table', () => {
    expect(serviceFromUrlInProject('http://localhost:3000/x', gitea)).toBeNull();
    expect(serviceFromUrlInProject('https://github.com/o/r/pull/1', gitea)).toBe('GITHUB');
    expect(serviceFromUrlInProject('https://api.stripe.com/v1', gitlab)).toBe('STRIPE');
    expect(serviceFromUrlInProject('https://github.com/o/r', null)).toBe('GITHUB');
    expect(
      serviceFromUrlInProject('https://github.com/o/r', { gitProvider: 'GITEA', repoUrl: null })
    ).toBe('GITHUB');
  });

  test('the backend git host / repo URLs recognise a self-hosted host', () => {
    const selfHosted = {
      gitProvider: 'GITLAB',
      gitHostBaseUrl: 'https://git.example.test',
      gitRepoBaseUrl: 'https://git.example.test/team/agents'
    };
    // Any repo on that host, not only the project's own.
    expect(serviceFromUrlInProject('https://git.example.test/other/repo/-/merge_requests/2', selfHosted)).toBe(
      'GITLAB'
    );
    expect(
      serviceFromUrlInProject('https://git.example.test/team/agents', {
        gitProvider: 'GITEA',
        gitRepoBaseUrl: 'https://git.example.test/team/agents'
      })
    ).toBe('GITEA');
    expect(serviceFromUrlInProject('http://git.example.test/x', selfHosted)).toBeNull();
    expect(serviceFromUrlInProject('https://api.stripe.com/v1', selfHosted)).toBe('STRIPE');
    // No provider → nothing to attribute the host to.
    expect(
      serviceFromUrlInProject('https://git.example.test/x', { gitHostBaseUrl: 'https://git.example.test' })
    ).toBeNull();
  });

  test('projectGitInfo / projectRepoUrl prefer the backend URLs', () => {
    const project = {
      gitProvider: 'GITLAB' as const,
      githubRepoOwner: 'team',
      githubRepoName: 'agents',
      gitRepoBaseUrl: 'https://git.example.test/team/agents/',
      gitHostBaseUrl: 'https://git.example.test'
    };
    expect(projectRepoUrl(project)).toBe('https://git.example.test/team/agents');
    expect(projectCommitUrl(project, 'abc')).toBe('https://git.example.test/team/agents/-/commit/abc');
    expect(projectRepoUrl({ ...project, gitRepoBaseUrl: null })).toBe('https://gitlab.com/team/agents');
    expect(projectRepoUrl({ gitProvider: 'GITHUB', githubRepoOwner: null, githubRepoName: null })).toBeNull();
    expect(
      serviceFromUrlInProject('https://git.example.test/team/agents/-/merge_requests/1', projectGitInfo(project))
    ).toBe('GITLAB');
    expect(projectGitInfo(null)).toBeNull();
  });

  test('urlOrigin', () => {
    expect(urlOrigin('https://Example.com/a')).toBe('example.com:443');
    expect(urlOrigin('http://u:p@localhost:23001/a')).toBe('localhost:23001');
    expect(urlOrigin('example.com/a')).toBeNull();
  });
});

describe('vcsBrand', () => {
  test('git-backed projects show their provider, gitless none', () => {
    expect(vcsBrand({ gitProvider: 'GITLAB', githubRepoOwner: 'a', githubRepoName: 'b' })).toBe(
      'GITLAB'
    );
    expect(vcsBrand({ gitProvider: 'GITEA', githubRepoOwner: 'a', githubRepoName: 'b' })).toBe(
      'GITEA'
    );
    expect(vcsBrand({ githubRepoOwner: 'a', githubRepoName: 'b' })).toBe('GITHUB');
    expect(
      vcsBrand({ gitProvider: 'GITHUB', githubRepoOwner: null, githubRepoName: null })
    ).toBeNull();
    expect(vcsBrand(null)).toBeNull();
    expect(isGitBacked({ githubRepoOwner: 'a', githubRepoName: '' })).toBe(false);
  });
});
