import { queryOptions } from '@tanstack/react-query';
import { getAuditLog, type AuditLogFilters } from './service';

export const auditLogKeys = {
  all: ['audit-log'] as const,
  list: (orgId: string, filters: AuditLogFilters = {}) => [...auditLogKeys.all, 'list', orgId, filters] as const
};

/** `limitOrFilters`: a bare number is the legacy `limit`-only form (project activity card). */
export const auditLogQueryOptions = (orgId: string, limitOrFilters?: number | AuditLogFilters) => {
  const filters: AuditLogFilters =
    typeof limitOrFilters === 'number' ? { limit: limitOrFilters } : (limitOrFilters ?? {});
  return queryOptions({
    queryKey: auditLogKeys.list(orgId, filters),
    queryFn: () => getAuditLog(orgId, filters)
  });
};
