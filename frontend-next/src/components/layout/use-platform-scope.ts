'use client';

import { environmentsQueryOptions } from '@/features/platform/environments/api/queries';
import { organizationQueryOptions } from '@/features/platform/orgs/api/queries';
import { projectsQueryOptions } from '@/features/platform/projects/api/queries';
import { useQuery } from '@tanstack/react-query';
import { useParams } from 'next/navigation';
import * as React from 'react';

/**
 * Resolves the org → project → environment scope the shell (sidebar + topbar) renders against.
 *
 * `envId` comes from the route when present. On project-level routes (project overview, models)
 * there's no `envId` in the URL, but the redesigned sidebar still shows the environment-scoped nav
 * (Build/Observe/Ship) — so `navEnvId` falls back to the project's default environment (or its
 * first), the same target `ProjectEnvironmentSwitcher` used to pick when switching projects.
 *
 * Org-level routes (org overview, projects list, settings) have no `projectId` either, but the
 * design keeps the project context in the sidebar there too (e.g. Support Bot / main, nothing
 * active). `navProjectId` is therefore the route's project, else the last project visited in this
 * org (localStorage, per-browser convenience), else the org's first project. `projectId`/`project`
 * stay route-only (the breadcrumbs depend on that).
 */
export function usePlatformScope() {
  const params = useParams<{ orgId?: string; projectId?: string; envId?: string }>();
  const { orgId, projectId, envId } = params;

  const { data: org } = useQuery({ ...organizationQueryOptions(orgId ?? ''), enabled: !!orgId });
  const { data: projects } = useQuery({ ...projectsQueryOptions(orgId ?? ''), enabled: !!orgId });

  const lastKey = orgId ? `ap:last-project:${orgId}` : undefined;
  const [lastProjectId, setLastProjectId] = React.useState<string | undefined>();
  React.useEffect(() => {
    if (!lastKey) return;
    try {
      if (projectId) localStorage.setItem(lastKey, projectId);
      // oxlint-disable-next-line react/set-state-in-effect -- localStorage is client-only
      else setLastProjectId(localStorage.getItem(lastKey) ?? undefined);
    } catch {
      // storage unavailable (private mode etc.) — fall back to the first project
    }
  }, [lastKey, projectId]);

  const navProjectId =
    projectId ??
    (lastProjectId && projects?.some((p) => p.id === lastProjectId) ? lastProjectId : projects?.[0]?.id);

  const { data: environments } = useQuery({
    ...environmentsQueryOptions(navProjectId ?? ''),
    enabled: !!navProjectId
  });

  const project = projects?.find((p) => p.id === projectId);
  const navProject = projects?.find((p) => p.id === navProjectId);
  const defaultEnv = environments?.find((e) => e.isDefault) ?? environments?.[0];
  const env = envId ? environments?.find((e) => e.id === envId) : undefined;
  const navEnvId = envId ?? defaultEnv?.id;
  const navEnv = env ?? defaultEnv;

  return {
    orgId,
    projectId,
    envId,
    navEnvId,
    org,
    projects,
    project,
    navProjectId,
    navProject,
    environments,
    env,
    navEnv,
    defaultEnv
  };
}

/** Two-letter initials for a project/org tile ("Support Bot" → "SB"). */
export function initialsOf(name: string | undefined): string {
  if (!name) return '··';
  const words = name.trim().split(/[\s_-]+/).filter(Boolean);
  if (words.length >= 2) return (words[0][0] + words[1][0]).toUpperCase();
  return name.slice(0, 2).toUpperCase();
}
