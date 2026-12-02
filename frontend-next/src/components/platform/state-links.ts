/**
 * "Way back" links for not-found states, derived from the platform route shape
 * (`/orgs/[orgId]/projects/[projectId]/env/[envId]/<resource>/[id]/…`). Pure, no React.
 */

/** List segments that have their own page, and how a "Back to …" link names them. */
const LIST_LABELS: Record<string, string> = {
  projects: 'projects',
  agents: 'agents',
  tools: 'tools',
  conversations: 'conversations',
  'knowledge-bases': 'knowledge bases',
  subagents: 'subagents',
  models: 'models & data',
  configs: 'models',
  settings: 'settings'
};

/** The page a bare id segment belongs to, keyed by the segment before it. */
const DETAIL_LABELS: Record<string, string> = {
  orgs: 'organization',
  projects: 'project',
  env: 'environment',
  agents: 'agent',
  tools: 'tool'
};

/** Segments with no page of their own (`/orgs`, `/projects/p/env`, `/models/connections`, …). */
const NO_PAGE = new Set(['orgs', 'env', 'connections', 'connect']);

/**
 * The nearest ancestor route that has its own page:
 * `/orgs/o/projects/p/env/e/agents/a` → `…/env/e/agents` ("Back to agents");
 * `/orgs/o/projects/p/env/e` → `/orgs/o/projects/p` ("Back to project");
 * `/orgs/o` → `/` ("Go to home").
 */
export function parentHref(pathname: string | null | undefined): { href: string; label: string } {
  const parts = (pathname ?? '/').split(/[?#]/)[0].split('/').filter(Boolean);
  const parent = parts.slice(0, -1);
  while (parent.length > 0 && (NO_PAGE.has(parent[parent.length - 1]) || parent[parent.length - 2] === 'connect')) {
    parent.pop();
  }
  if (parent.length < 2) return { href: '/', label: 'Go to home' };
  const last = parent[parent.length - 1];
  const name = LIST_LABELS[last] ?? DETAIL_LABELS[parent[parent.length - 2]];
  return { href: `/${parent.join('/')}`, label: name ? `Back to ${name}` : 'Go back' };
}
