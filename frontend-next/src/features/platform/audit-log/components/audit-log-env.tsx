'use client';

import { useQueries, useQuery } from '@tanstack/react-query';
import { environmentsQueryOptions } from '@/features/platform/environments/api/queries';
import { projectsQueryOptions } from '@/features/platform/projects/api/queries';
import { cn } from '@/lib/utils';
import type { EnvInfo } from './audit-log-lib';

/** environmentId → {name, project}, across every project in the org. */
export function useEnvironmentIndex(orgId: string): Map<string, EnvInfo> {
  const { data: projects = [] } = useQuery(projectsQueryOptions(orgId));
  const envs = useQueries({ queries: projects.map((p) => environmentsQueryOptions(p.id)) });
  const index = new Map<string, EnvInfo>();
  projects.forEach((p, i) => {
    for (const env of envs[i]?.data ?? []) {
      index.set(env.id, { name: env.name, isDefault: env.isDefault, projectName: p.name });
    }
  });
  return index;
}

export function EnvChip({ env }: { env: EnvInfo }) {
  return (
    <span
      className={cn(
        'rounded-tag shrink-0 px-[7px] py-px font-mono text-label',
        env.isDefault ? 'bg-sidebar text-ink' : 'bg-brand-soft text-brand-text'
      )}
    >
      {env.name}
    </span>
  );
}
