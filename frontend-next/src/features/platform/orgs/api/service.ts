'use client';

// Real backend calls via the codegen'd, typed `openapi-fetch` client (see
// `@/lib/platform-api/typed-client`) — request/response shapes here are checked directly against
// the backend's real OpenAPI doc at compile time, not hand-typed.
// Endpoints: `GET /orgs`, `GET /orgs/{orgId}`.

import { platformApi } from '@/lib/platform-api/typed-client';
import type { Organization } from '@/types/platform';

export async function getOrganizations(): Promise<Organization[]> {
  const { data, error } = await platformApi.GET('/api/v1/orgs');
  if (error) throw error;
  return (data ?? []) as Organization[];
}

export async function getOrganization(orgId: string): Promise<Organization> {
  const { data, error } = await platformApi.GET('/api/v1/orgs/{orgId}', {
    params: { path: { orgId } }
  });
  if (error) throw error;
  return data as Organization;
}

// `PATCH /api/v1/orgs/{orgId}` is a new endpoint (partial update — only `domain` is settable
// today, see root CLAUDE.md's "Org domain — not editable after creation" gap) and isn't in the
// checked-in OpenAPI snapshot yet, so `platformApi.PATCH` is cast through `as any` here — same
// treatment `github-app-config/api/service.ts`/`knowledge-bases/api/service.ts` give endpoints
// their own snapshot predates. A duplicate domain comes back as a 409
// (`{errorCode: "DOMAIN_ALREADY_IN_USE", message}`), which `openapi-fetch` surfaces via `error`
// like any other non-2xx response — callers (the mutation hook) just need to catch and toast it.
export async function updateOrganization(orgId: string, domain: string | null): Promise<Organization> {
  const patch = platformApi.PATCH as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await patch('/api/v1/orgs/{orgId}', {
    params: { path: { orgId } },
    body: { domain }
  });
  if (error) throw error;
  return data as Organization;
}

/**
 * Extracts a readable message from a thrown `updateOrganization` error — same pattern
 * `model-configs/api/service.ts`'s `getApiErrorMessage` already uses: `openapi-fetch` throws the
 * parsed response body as-is, and both the duplicate-domain 409
 * (`{errorCode: "DOMAIN_ALREADY_IN_USE", message}`) and a 404 (`{errorCode: "NOT_FOUND", message}`)
 * from `GlobalExceptionHandler`/`OrganizationController#update` are shaped `{errorCode, message}`.
 * Returns `undefined` for anything else so the caller falls back to a generic toast.
 */
export function getUpdateOrganizationErrorMessage(error: unknown): string | undefined {
  if (
    error &&
    typeof error === 'object' &&
    'message' in error &&
    typeof (error as { message: unknown }).message === 'string'
  ) {
    return (error as { message: string }).message;
  }
  return undefined;
}
