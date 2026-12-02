/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import { parentHref } from './state-links';

const env = '/orgs/o/projects/p/env/e';

describe('parentHref', () => {
  test('a detail page goes back to its list', () => {
    expect(parentHref(`${env}/agents/a`)).toEqual({ href: `${env}/agents`, label: 'Back to agents' });
    expect(parentHref(`${env}/tools/t`)).toEqual({ href: `${env}/tools`, label: 'Back to tools' });
    expect(parentHref(`${env}/conversations/c`)).toEqual({ href: `${env}/conversations`, label: 'Back to conversations' });
    expect(parentHref(`${env}/agents/a/subagents/c`)).toEqual({ href: `${env}/agents/a/subagents`, label: 'Back to subagents' });
  });

  test('an environment goes back to its project (there is no /env page)', () => {
    expect(parentHref(env)).toEqual({ href: '/orgs/o/projects/p', label: 'Back to project' });
  });

  test('a project goes back to the projects list; an org goes home', () => {
    expect(parentHref('/orgs/o/projects/p')).toEqual({ href: '/orgs/o/projects', label: 'Back to projects' });
    expect(parentHref('/orgs/o')).toEqual({ href: '/', label: 'Go to home' });
    expect(parentHref('/orgs/o/settings')).toEqual({ href: '/orgs/o', label: 'Back to organization' });
  });

  test('connection routes skip segments without a page', () => {
    expect(parentHref('/orgs/o/projects/p/models/connections/c').href).toBe('/orgs/o/projects/p/models');
    expect(parentHref('/orgs/o/projects/p/models/connect/llm/openai').href).toBe('/orgs/o/projects/p/models');
  });

  test('ignores query strings', () => {
    expect(parentHref(`${env}/agents/a?tab=x`).href).toBe(`${env}/agents`);
  });
});
