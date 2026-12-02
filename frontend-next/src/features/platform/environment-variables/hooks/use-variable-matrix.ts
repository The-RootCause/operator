'use client';

import { useQueries, useQuery, useSuspenseQuery } from '@tanstack/react-query';
import { agentsQueryOptions } from '@/features/platform/agents/api/queries';
import { environmentsQueryOptions } from '@/features/platform/environments/api/queries';
import { toolsQueryOptions } from '@/features/platform/tools/api/queries';
import { environmentVariablesQueryOptions } from '../api/queries';
import { buildRows, findGaps, findReferences, type Column } from '../lib/matrix';
import type { EnvVar } from '../lib/variable-schema';

/**
 * The data behind the matrix: the current environment's variables (suspense), every other
 * environment's when `compare` is on (`useQueries`), and this environment's agents/tools for the
 * "Used by" references. Recomputed per render (a handful of keys × environments) — not memoized,
 * since `useQueries` hands back a fresh array each render and memoizing on it would never hit.
 */
export function useVariableMatrix({
  projectId,
  envId,
  compare
}: {
  projectId: string;
  envId: string;
  compare: boolean;
}) {
  const { data: currentVars } = useSuspenseQuery(environmentVariablesQueryOptions(envId));
  const { data: environments = [] } = useQuery(environmentsQueryOptions(projectId));
  const { data: agents = [] } = useQuery(agentsQueryOptions(envId));
  const { data: tools = [] } = useQuery(toolsQueryOptions(envId));

  // Project order (default environment first), not alphabetical — matches the environment switcher.
  const otherEnvs = environments.filter((e) => e.id !== envId);
  const currentEnv = environments.find((e) => e.id === envId);
  const otherQueries = useQueries({
    queries: otherEnvs.map((e) => ({ ...environmentVariablesQueryOptions(e.id), enabled: compare }))
  });

  const columns: Column[] = [
    { env: currentEnv, id: envId, isCurrent: true, loading: false },
    ...(compare
      ? otherEnvs.map((env, i) => ({
          env,
          id: env.id,
          isCurrent: false,
          loading: otherQueries[i]?.isPending ?? true
        }))
      : [])
  ];

  const perEnv = new Map<string, EnvVar[]>();
  perEnv.set(envId, currentVars);
  if (compare) {
    otherEnvs.forEach((e, i) => {
      const data = otherQueries[i]?.data;
      if (data) perEnv.set(e.id, data);
    });
  }
  const rows = buildRows(envId, perEnv, (key) => findReferences(key, agents, tools));

  return {
    rows,
    columns,
    otherEnvs,
    currentEnvName: currentEnv?.name ?? 'this environment',
    allColumnsLoaded: columns.every((c) => !c.loading),
    gaps: compare ? findGaps(rows, columns) : []
  };
}
