import type { Icons } from '@/components/icons';
import { SidebarVariantContext, useSidebarState } from '@/components/layout/sidebar-state';
import { usePlatformScope } from '@/components/layout/use-platform-scope';
import { agentsQueryOptions } from '@/features/platform/agents/api/queries';
import { conversationsQueryOptions } from '@/features/platform/conversations/api/queries';
import { environmentVariablesQueryOptions } from '@/features/platform/environment-variables/api/queries';
import { aheadBaseFor } from '@/features/platform/environments/lib/pipeline';
import { mergePreviewQueryOptions } from '@/features/platform/merge/api/queries';
import { environmentKnowledgeBaseQueryOptions } from '@/features/platform/knowledge-bases/api/queries';
import { connectionsQueryOptions } from '@/features/platform/connections/api/queries';
import { observabilityDestinationsQueryOptions } from '@/features/platform/observability/api/queries';
import { toolCallHistoryQueryOptions } from '@/features/platform/tool-call-history/api/queries';
import { toolsQueryOptions } from '@/features/platform/tools/api/queries';
import { functionsQueryOptions } from '@/features/platform/functions/api/queries';
import { skillsQueryOptions } from '@/features/platform/skills/api/queries';
import { webhooksQueryOptions } from '@/features/platform/webhooks/api/queries';
import { useQuery } from '@tanstack/react-query';
import * as React from 'react';

/** Shared types, constants and hooks for `platform-sidebar.tsx` and its section components. */

export type IconCmp = (typeof Icons)['agents'];

export interface NavItem {
  key: string;
  label: string;
  href: string;
  icon: IconCmp;
  count?: number;
  /** `exact` = only the href itself is active; otherwise any sub-route is too. */
  exact?: boolean;
}

export interface NavGroup {
  label: string;
  items: NavItem[];
}

/** Sections that exist under every environment — switching environment keeps you in them. */
export const ENV_SECTIONS = new Set([
  'agents',
  'tools',
  'functions',
  'skills',
  'knowledge-bases',
  'variables',
  'webhooks',
  'conversations',
  'tool-calls',
  'merge'
]);

export const COUNT_STALE_MS = 60_000;

/**
 * How many changes the current environment is ahead of the environment it merges into
 * (`GET …/merge-preview` → `aheadBy`) — the design's "1 ahead" branch note and the Changes
 * badge. The base is its fork parent, or (git-backed) the default environment; see
 * `aheadBaseFor` (it always used the default environment, so every environment not forked
 * from it fired a 400ing preview on each page load). `undefined` when there's no valid base or
 * while/if the preview can't load.
 */
export function useAheadBy() {
  const { navEnv, environments, navProject } = usePlatformScope();
  const isGitless = !!navProject && (!navProject.githubRepoOwner || !navProject.githubRepoName);
  const base = navProject ? aheadBaseFor(navEnv, environments, isGitless) : undefined;
  const enabled = !!navEnv && !!base && navEnv.id !== base.id;
  const { data } = useQuery({
    ...mergePreviewQueryOptions(navEnv?.id ?? '', base?.id ?? ''),
    enabled,
    staleTime: COUNT_STALE_MS
  });
  return enabled ? data?.aheadBy : undefined;
}

export function useNavCounts(projectId?: string, envId?: string) {
  const enabledEnv = !!envId;
  const e = envId ?? '';
  const { data: agents } = useQuery({ ...agentsQueryOptions(e), enabled: enabledEnv });
  const { data: tools } = useQuery({ ...toolsQueryOptions(e), enabled: enabledEnv });
  const { data: functions } = useQuery({
    ...functionsQueryOptions(e),
    enabled: enabledEnv,
    staleTime: COUNT_STALE_MS
  });
  // 404 = no skills library on this backend: the count just stays empty.
  const { data: skills } = useQuery({
    ...skillsQueryOptions(e),
    enabled: enabledEnv,
    staleTime: COUNT_STALE_MS
  });
  const { data: kb } = useQuery({
    ...environmentKnowledgeBaseQueryOptions(e),
    enabled: enabledEnv
  });
  const { data: vars } = useQuery({
    ...environmentVariablesQueryOptions(e),
    enabled: enabledEnv,
    staleTime: COUNT_STALE_MS
  });
  const { data: webhooks } = useQuery({
    ...webhooksQueryOptions(e),
    enabled: enabledEnv,
    staleTime: COUNT_STALE_MS
  });
  const { data: conversations } = useQuery({
    ...conversationsQueryOptions(e),
    enabled: enabledEnv,
    staleTime: COUNT_STALE_MS
  });
  const { data: toolCalls } = useQuery({
    ...toolCallHistoryQueryOptions(e),
    enabled: enabledEnv,
    staleTime: COUNT_STALE_MS
  });
  // "Models" counts the project's Models & data connections (e.g. "Models 2").
  const { data: models } = useQuery({
    ...connectionsQueryOptions(projectId ?? ''),
    enabled: !!projectId,
    staleTime: COUNT_STALE_MS
  });
  // "Observability" counts the project's ENABLED trace destinations.
  const { data: destinations } = useQuery({
    ...observabilityDestinationsQueryOptions(projectId ?? ''),
    enabled: !!projectId,
    staleTime: COUNT_STALE_MS
  });
  return {
    agents: agents?.length,
    tools: tools?.length,
    functions: functions?.length,
    skills: skills?.length,
    kbSources: kb ? kb.sources.length : undefined,
    vars: vars?.length,
    webhooks: webhooks?.length,
    conversations: conversations?.length,
    toolCalls: toolCalls?.length,
    models: models?.length,
    observability: destinations?.filter((d) => d.enabled).length
  };
}

/** True when rail-only behaviour (tooltips, side-opening menus) should be on. */
export function useRailBehaviour() {
  const { isRail } = useSidebarState();
  const variant = React.useContext(SidebarVariantContext);
  return isRail && variant === 'docked';
}

/** In the drawer, antd menus render inside the sheet (keeps them inside its focus trap and stops
 *  a click on a menu item counting as an outside press that closes the sheet). */
export function usePopupContainer() {
  const variant = React.useContext(SidebarVariantContext);
  return variant === 'drawer'
    ? (node: HTMLElement) =>
        (node.closest('[data-slot=sheet-content]') as HTMLElement | null) ?? document.body
    : undefined;
}
