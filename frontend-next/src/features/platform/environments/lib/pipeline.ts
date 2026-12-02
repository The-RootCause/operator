import type { PillTone } from '@/components/platform/ds';
import type { Environment, TrafficSplitSummary } from '@/types/platform';

/**
 * Promote-pipeline helpers for the project overview (feature → staging → main cards) and the
 * fork dialog. Pure derivations from real data only:
 *
 * - **Role** — `isDefault` is production; an environment receiving an enabled traffic split from
 *   the default environment is a canary; a `feature/…`-style branch/name is a feature env. There's
 *   no backend "environment kind" field, so anything else gets no role pill rather than a guess.
 * - **Traffic share** — computed from the default environment's own traffic-split rules
 *   (`GET /environments/{defaultId}/traffic-splits`): a split target gets its rule's percentage,
 *   the default environment keeps the remainder. This is "share of the default environment's
 *   inbound traffic", which is exactly what `TrafficSplitResolver` routes — there is no
 *   platform-wide live-traffic metric behind it.
 */
export type EnvRole = 'production' | 'canary' | 'feature' | 'other';

const FEATURE_PATTERN = /^(feature|feat|fix|hotfix|bugfix|exp|experiment)[/-]/i;

export function trafficShare(env: Environment, defaultEnvId: string | undefined, defaultSplits: TrafficSplitSummary[] | undefined): number | null {
  if (!defaultEnvId || !defaultSplits) return null;
  const enabled = defaultSplits.filter((s) => s.enabled);
  if (env.id === defaultEnvId) {
    return Math.max(0, 100 - enabled.reduce((sum, s) => sum + s.percentage, 0));
  }
  return enabled.filter((s) => s.targetEnvironmentId === env.id).reduce((sum, s) => sum + s.percentage, 0);
}

export function envRole(env: Environment, share: number | null): EnvRole {
  if (env.isDefault) return 'production';
  if (share != null && share > 0) return 'canary';
  if (FEATURE_PATTERN.test(env.branchName) || FEATURE_PATTERN.test(env.name)) return 'feature';
  return 'other';
}

export const ROLE_PILL: Record<EnvRole, { label: string; tone: PillTone } | null> = {
  production: { label: 'Production', tone: 'brand' },
  canary: { label: 'Canary', tone: 'primary' },
  feature: { label: 'Feature', tone: 'brand' },
  other: null
};

const ROLE_ORDER: Record<EnvRole, number> = { feature: 0, other: 1, canary: 2, production: 3 };

/** Left-to-right promote order: feature/other envs, then canaries, then production last. */
export function pipelineOrder<T extends { env: Environment; role: EnvRole }>(items: T[]): T[] {
  return items.toSorted((a, b) => ROLE_ORDER[a.role] - ROLE_ORDER[b.role] || a.env.name.localeCompare(b.env.name));
}

/**
 * Branch name suggested from an environment name — `feature-refunds` → `feature/refunds` for the
 * conventional prefixes, otherwise the slugified name as-is (fork dialog: "Generated from the
 * name. Edit it if you need to.").
 */
export function suggestBranchName(name: string): string {
  const slug = name
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9/_-]+/g, '-')
    .replace(/-{2,}/g, '-')
    .replace(/^-|-$/g, '');
  return slug.replace(/^(feature|feat|fix|hotfix|bugfix|release)-(?=.)/, '$1/');
}

/**
 * Whether a merge preview between `a` and `b` can succeed. Git-backed projects can compare
 * any two branches. A gitless merge needs a direct fork relationship — one forked from the other —
 * and the backend 400s for any other pair, so asking anyway only produced console errors on every
 * page load (sidebar badge, project and environment overviews).
 */
export function canMergeDirectly(a: Environment | undefined, b: Environment | undefined, isGitless: boolean): boolean {
  if (!a || !b || a.id === b.id) return false;
  if (!isGitless) return true;
  return a.forkedFromEnvironmentId === b.id || b.forkedFromEnvironmentId === a.id;
}

/**
 * The environment `env`'s "N ahead" count compares against: its fork parent when it has one
 * (the only gitless merge target that makes sense for a child), else — git-backed only — the
 * project's default environment. Undefined when there's nothing it can merge into.
 */
export function aheadBaseFor(env: Environment | undefined, environments: Environment[] | undefined, isGitless: boolean): Environment | undefined {
  if (!env || !environments) return undefined;
  const parent = env.forkedFromEnvironmentId ? environments.find((e) => e.id === env.forkedFromEnvironmentId) : undefined;
  if (parent) return parent;
  if (isGitless || env.isDefault) return undefined;
  return environments.find((e) => e.isDefault);
}
