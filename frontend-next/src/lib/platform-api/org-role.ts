/**
 * Org roles as the backend grants them: `/bff/session`'s `roles` carries one
 * `ROLE_ORG_<orgSlug>_<OWNER|ADMIN|MEMBER>` per membership (`OrgRole.authority`). The rank order
 * matches `@orgAccess.atLeast(...)` — see infra/CLAUDE.md "Org authorization" for which endpoints
 * need which role. Pure, usable from server and client code.
 */

export type OrgRole = 'OWNER' | 'ADMIN' | 'MEMBER';

const RANK: Record<OrgRole, number> = { MEMBER: 1, ADMIN: 2, OWNER: 3 };

/**
 * The caller's role in the org with `orgSlug`, or `null` when they have none (or the slug is
 * unknown yet). Matches on the exact `ROLE_ORG_<slug>_` prefix, so a slug containing `_` or a
 * slug that's a prefix of another (`acme` vs `acme-dev`) can't be confused.
 */
export function orgRoleFrom(roles: readonly string[] | undefined, orgSlug: string | undefined): OrgRole | null {
  if (!roles || !orgSlug) return null;
  const prefix = `ROLE_ORG_${orgSlug}_`;
  let best: OrgRole | null = null;
  for (const r of roles) {
    if (!r.startsWith(prefix)) continue;
    const role = r.slice(prefix.length);
    if (role !== 'OWNER' && role !== 'ADMIN' && role !== 'MEMBER') continue;
    if (!best || RANK[role] > RANK[best]) best = role;
  }
  return best;
}

/** `true` when `role` is at least `required` (OWNER ⊇ ADMIN ⊇ MEMBER). */
export function roleAtLeast(role: OrgRole | null | undefined, required: OrgRole): boolean {
  return !!role && RANK[role] >= RANK[required];
}

/** Tooltip/inline reason for a control the caller's role can't use. */
export function roleRequiredReason(required: OrgRole): string {
  return required === 'OWNER'
    ? 'Only organization owners can do this.'
    : 'Only organization admins and owners can do this.';
}
