import { z } from 'zod';

// Backs the "Organization domain" settings card (`PATCH /api/v1/orgs/{orgId}`) — the only
// self-service fix for root CLAUDE.md's "Org domain — not editable after creation" gap: a
// typo'd/missing `domain` previously locked an org out of email-domain auto-join
// (`POST /orgs/auto-join`) with no way to correct it short of a direct DB edit. Blank clears the
// domain, mirroring `OrganizationService.updateDomain`'s own normalization (trim, blank -> null).
const DOMAIN_PATTERN = /^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$/i;

export const orgDomainFormSchema = z.object({
  domain: z
    .string()
    .trim()
    .refine((value) => value.length === 0 || DOMAIN_PATTERN.test(value), {
      message: 'Enter a valid domain, e.g. acme.com'
    })
});

export type OrgDomainFormValues = z.infer<typeof orgDomainFormSchema>;

/** Blank input means "clear the domain" -> `null`, not an empty string, matching the PATCH DTO. */
export function buildOrgDomainPayload(values: OrgDomainFormValues): string | null {
  const trimmed = values.domain.trim();
  return trimmed.length === 0 ? null : trimmed;
}
