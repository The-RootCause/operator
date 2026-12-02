'use client';

import { organizationQueryOptions } from '@/features/platform/orgs/api/queries';
import { orgRoleFrom, roleAtLeast, roleRequiredReason, type OrgRole } from '@/lib/platform-api/org-role';
import { usePlatformSession, useProvidedOrgSlug } from '@/lib/platform-api/session-context';
import { useQuery } from '@tanstack/react-query';
import { useParams } from 'next/navigation';

export interface OrgRoleState {
  /** The caller's role in this org; `null` until the org (its slug) has loaded, or if not a member. */
  role: OrgRole | null;
  /** `false` while the org is still loading — callers shouldn't block anything yet. */
  known: boolean;
  isOwner: boolean;
  /** ADMIN or OWNER — the role every admin-only action in infra/CLAUDE.md's matrix needs. */
  isAdmin: boolean;
  /**
   * `true` unless the role is known AND below `required`. Optimistic while loading: the backend
   * still enforces every rule, this only decides what the UI offers.
   */
  can: (required: OrgRole) => boolean;
  /** Why a control is disabled for `required`, or `undefined` when allowed. */
  reason: (required: OrgRole) => string | undefined;
}

/**
 * The signed-in user's role in an org (`orgId` defaults to the current route's `[orgId]`), from
 * `/bff/session`'s `ROLE_ORG_<slug>_<ROLE>` list (via `SessionProvider`) matched against the org's
 * slug. Use it to hide admin-only actions or disable them with `reason(...)` as the tooltip, so a
 * MEMBER isn't offered something that then 403s.
 */
export function useOrgRole(orgId?: string): OrgRoleState {
  const params = useParams<{ orgId?: string }>();
  const id = orgId ?? params?.orgId;
  const session = usePlatformSession();
  const providedSlug = useProvidedOrgSlug(id);
  const { data: org } = useQuery({ ...organizationQueryOptions(id ?? ''), enabled: !!id && !providedSlug });
  const slug = providedSlug ?? org?.slug;
  const known = !!slug && !!session;
  const role = known ? orgRoleFrom(session?.roles, slug) : null;
  const can = (required: OrgRole) => !known || roleAtLeast(role, required);
  return {
    role,
    known,
    isOwner: roleAtLeast(role, 'OWNER'),
    isAdmin: roleAtLeast(role, 'ADMIN'),
    can,
    reason: (required) => (can(required) ? undefined : roleRequiredReason(required))
  };
}
