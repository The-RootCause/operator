'use client';

// Real backend calls via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client` and `../../orgs/api/service.ts`'s comment for why.
// Endpoint: `GET /orgs/{orgId}/audit-log`.

import { platformApi } from '@/lib/platform-api/typed-client';
import type { AuditActorType, AuditLogEntry } from '@/types/platform';

/**
 * DB-side filters of `GET /orgs/{orgId}/audit-log` (`AuditLogController`): applied before `limit`,
 * so a narrow filter still returns its newest `limit` matches rather than a filtered slice of the
 * org's newest rows. `entityType` matches case-insensitively; `since` is an ISO-8601 instant.
 */
export interface AuditLogFilters {
  limit?: number;
  actorType?: AuditActorType;
  entityType?: string;
  since?: string;
}

export async function getAuditLog(orgId: string, filters: AuditLogFilters = {}): Promise<AuditLogEntry[]> {
  const query = Object.fromEntries(Object.entries(filters).filter(([, v]) => v !== undefined && v !== ''));
  const { data, error } = await platformApi.GET('/api/v1/orgs/{orgId}/audit-log', {
    // The checked-in OpenAPI snapshot predates the `actorType`/`entityType`/`since` params.
    params: { path: { orgId }, query: (Object.keys(query).length ? query : undefined) as { limit?: number } }
  });
  if (error) throw error;
  return (data ?? []) as AuditLogEntry[];
}
