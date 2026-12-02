'use client';

/**
 * Topbar breadcrumb — 2026-11 redesign (`Topbar.dc.html`'s `c1 / c2 / c3`): plain muted crumbs
 * separated by faint slashes, the last one ink/500. Builds the full org → project → environment →
 * section → entity → sub-section chain from the pathname + params, resolving real names from
 * already-cached list queries (org, project, environment, agent, tool, model config), then shows
 * only the last three — exactly how the canvas reads ("Support Bot / main / Agents",
 * "main / Agents / Oracle"). Earlier crumbs stay reachable from the sidebar switchers.
 */

import { Icons } from '@/components/icons';
import { usePlatformScope } from '@/components/layout/use-platform-scope';
import { Dropdown } from 'antd';
import { agentsQueryOptions } from '@/features/platform/agents/api/queries';
import { environmentKnowledgeBaseQueryOptions } from '@/features/platform/knowledge-bases/api/queries';
import { modelConfigsQueryOptions } from '@/features/platform/model-configs/api/queries';
import { connectionCatalogQueryOptions, connectionsQueryOptions } from '@/features/platform/connections/api/queries';
import { TYPE_FROM_SLUG, TYPE_LABELS, type ConnectionTypeSlug } from '@/features/platform/connections/types';
import { providerName } from '@/components/icons/provider-tile';
import { observabilityDestinationQueryOptions, observabilityPresetsQueryOptions } from '@/features/platform/observability/api/queries';
import { toolsQueryOptions } from '@/features/platform/tools/api/queries';
import { functionsQueryOptions } from '@/features/platform/functions/api/queries';
import { skillsQueryOptions } from '@/features/platform/skills/api/queries';
import { useQuery } from '@tanstack/react-query';
import Link from 'next/link';
import { useParams, usePathname, useSearchParams } from 'next/navigation';
import * as React from 'react';

const SECTION_LABELS: Record<string, string> = {
  agents: 'Agents',
  tools: 'Tools',
  functions: 'Functions',
  skills: 'Skills',
  'knowledge-bases': 'Knowledge',
  variables: 'Variables',
  webhooks: 'Webhooks',
  conversations: 'Conversations',
  'tool-calls': 'Tool calls',
  merge: 'Changes',
  models: 'Models',
  integrations: 'Integrations',
  observability: 'Observability',
  projects: 'Projects',
  settings: 'Settings',
  subagents: 'Subagents'
};

interface Crumb {
  label: string;
  href?: string;
}

/** Org settings tabs (`?tab=`, default `api-keys`) — design: "Acme Dev / Settings / API keys". */
const SETTINGS_TABS: Record<string, string> = {
  general: 'General',
  'api-keys': 'API keys',
  sso: 'Single sign-on',
  'audit-log': 'Audit log',
  'github-app': 'GitHub'
};

function short(id: string) {
  return id.length > 8 ? id.slice(0, 8) : id;
}

export function PlatformBreadcrumbs({ max = 3 }: { max?: number }) {
  const pathname = usePathname();
  const params = useParams<{
    agentId?: string;
    toolId?: string;
    functionId?: string;
    skillId?: string;
    modelConfigId?: string;
    childAgentId?: string;
    conversationId?: string;
    connectionId?: string;
    type?: string;
    provider?: string;
    preset?: string;
    destinationId?: string;
  }>();
  const { orgId, projectId, envId, org, project, env, environments } = usePlatformScope();
  const search = useSearchParams();
  const tab = search.get('tab');
  const target = search.get('target');
  const onKb = !!envId && pathname.endsWith('/knowledge-bases');
  const { data: kb } = useQuery({ ...environmentKnowledgeBaseQueryOptions(envId ?? ''), enabled: onKb });
  const { agentId, toolId, functionId, skillId, modelConfigId, childAgentId, conversationId } = params;

  const { data: agents } = useQuery({ ...agentsQueryOptions(envId ?? ''), enabled: !!envId && !!agentId });
  const { data: tools } = useQuery({ ...toolsQueryOptions(envId ?? ''), enabled: !!envId && !!toolId });
  const { data: functions } = useQuery({ ...functionsQueryOptions(envId ?? ''), enabled: !!envId && !!functionId && functionId !== 'new' });
  const { data: skills } = useQuery({ ...skillsQueryOptions(envId ?? ''), enabled: !!envId && !!skillId && skillId !== 'new' });
  const { data: models } = useQuery({
    ...modelConfigsQueryOptions(projectId ?? ''),
    enabled: !!projectId && !!modelConfigId
  });

  // Models & data: "Support Bot / Project / Models & data" on the page,
  // "Models & data / Language model / Connect OpenAI" in a wizard.
  const { data: connections } = useQuery({
    ...connectionsQueryOptions(projectId ?? ''),
    enabled: !!projectId && !!params.connectionId
  });
  const { data: catalog } = useQuery({
    ...connectionCatalogQueryOptions(projectId ?? ''),
    enabled: !!projectId && !!params.provider
  });
  const modelsBase = orgId && projectId ? `/orgs/${orgId}/projects/${projectId}/models` : null;
  const modelsCrumbs = React.useMemo<Crumb[] | null>(() => {
    if (!modelsBase || !pathname.startsWith(modelsBase)) return null;
    const rest = pathname.slice(modelsBase.length);
    const root: Crumb = { label: 'Models & data', href: modelsBase };
    if (rest === '' || rest === '/') return [{ label: project?.name ?? '', href: `/orgs/${orgId}/projects/${projectId}` }, { label: 'Project' }, { label: 'Models & data' }];
    if (params.type && params.provider) {
      const t = TYPE_FROM_SLUG[params.type as ConnectionTypeSlug];
      const prov = params.provider.toUpperCase();
      const name = catalog?.find((c) => c.provider === prov && c.type === t)?.name ?? providerName(prov);
      return [root, { label: t ? TYPE_LABELS[t] : params.type }, { label: `Connect ${name}` }];
    }
    if (params.connectionId) {
      const c = connections?.find((x) => x.id === params.connectionId);
      return [root, { label: c ? TYPE_LABELS[c.type] : 'Connection' }, { label: c?.name ?? short(params.connectionId) }];
    }
    return null;
  }, [modelsBase, pathname, orgId, projectId, project, params.type, params.provider, params.connectionId, connections, catalog]);

  // Observability (its own project page): "Support Bot / Observability", and in the wizard
  // "Support Bot / Observability / Connect Braintrust" (or the destination's name when managing).
  const obsBase = orgId && projectId ? `/orgs/${orgId}/projects/${projectId}/observability` : null;
  const onObs = !!obsBase && (pathname === obsBase || pathname.startsWith(`${obsBase}/`));
  const { data: obsPresets } = useQuery({ ...observabilityPresetsQueryOptions(), enabled: onObs && !!params.preset });
  const { data: obsDestination } = useQuery({
    ...observabilityDestinationQueryOptions(projectId ?? '', params.destinationId ?? ''),
    enabled: onObs && !!params.destinationId
  });
  const obsCrumbs = React.useMemo<Crumb[] | null>(() => {
    if (!obsBase || !onObs) return null;
    const projectCrumb: Crumb = { label: project?.name ?? '', href: `/orgs/${orgId}/projects/${projectId}` };
    if (pathname === obsBase) return [projectCrumb, { label: 'Observability' }];
    const root: Crumb = { label: 'Observability', href: obsBase };
    if (params.preset) {
      const id = params.preset.toLowerCase();
      const label = obsPresets?.find((p) => p.id === id)?.label ?? providerName(id.toUpperCase());
      return [projectCrumb, root, { label: `Connect ${label}` }];
    }
    if (params.destinationId) return [projectCrumb, root, { label: obsDestination?.name ?? short(params.destinationId) }];
    return [projectCrumb, root];
  }, [obsBase, onObs, pathname, orgId, projectId, project, params.preset, params.destinationId, obsPresets, obsDestination]);

  const crumbs = React.useMemo<Crumb[]>(() => {
    if (!orgId) return [];
    if (modelsCrumbs) return modelsCrumbs;
    if (obsCrumbs) return obsCrumbs;
    const nameOf: Record<string, string> = {};
    if (orgId) nameOf[orgId] = org?.name ?? short(orgId);
    if (projectId) nameOf[projectId] = project?.name ?? short(projectId);
    if (envId) nameOf[envId] = env?.name ?? short(envId);
    if (agentId) nameOf[agentId] = agentId === 'new' ? 'New agent' : (agents?.find((a) => a.id === agentId)?.name ?? short(agentId));
    if (childAgentId) nameOf[childAgentId] = agents?.find((a) => a.id === childAgentId)?.name ?? short(childAgentId);
    if (toolId) nameOf[toolId] = toolId === 'new' ? 'New tool' : (tools?.find((t) => t.id === toolId)?.slug ?? short(toolId));
    if (functionId) {
      const f = functions?.find((x) => x.id === functionId);
      nameOf[functionId] = functionId === 'new' ? 'New function' : (f?.name || f?.slug || short(functionId));
    }
    if (skillId) {
      const sk = skills?.find((x) => x.id === skillId);
      nameOf[skillId] = skillId === 'new' ? 'New skill' : (sk?.name || sk?.slug || short(skillId));
    }
    if (modelConfigId)
      nameOf[modelConfigId] =
        modelConfigId === 'new' ? 'New model' : (models?.find((m) => m.id === modelConfigId)?.modelName ?? short(modelConfigId));
    // Design: "main / Conversations / conv_6b21" — the id's first 4 chars.
    if (conversationId) nameOf[conversationId] = `conv_${conversationId.slice(0, 4)}`;

    const segments = pathname.split('/').filter(Boolean);
    const out: Crumb[] = [];
    let href = '';
    for (const seg of segments) {
      href += `/${seg}`;
      if (seg === 'orgs' || seg === 'env') continue;
      // `projects` is a real list page at org level, but only a path separator before a projectId.
      if (seg === 'projects' && projectId) continue;
      // Subagent detail reads "Agents / Oracle / Order Specialist" — no "Subagents" crumb.
      if (seg === 'subagents' && childAgentId) continue;
      if (nameOf[seg]) {
        out.push({ label: nameOf[seg], href });
        // Org-level pages read "Acme Dev / Organization / …" in the design.
        if (seg === orgId && !projectId && !pathname.startsWith(`/orgs/${orgId}/settings`))
          out.push({ label: 'Organization', href });
      } else if (SECTION_LABELS[seg]) out.push({ label: SECTION_LABELS[seg], href });
    }
    // Environment overview / project overview read better with an explicit last crumb.
    if (envId && pathname.endsWith(`/env/${envId}`)) out.push({ label: 'Overview' });
    else if (projectId && pathname.endsWith(`/projects/${projectId}`)) out.push({ label: 'Overview' });
    // The org root *is* the projects page ("Acme Dev / Organization / Projects").
    else if (!projectId && pathname === `/orgs/${orgId}`) out.push({ label: 'Projects' });
    // Settings: "Acme Dev / Settings / <section>".
    else if (pathname === `/orgs/${orgId}/settings`) out.push({ label: SETTINGS_TABS[tab ?? ''] ?? SETTINGS_TABS['api-keys'] });
    // Knowledge: "main / Knowledge / <KB>" (the backend KB has a slug, no display name).
    else if (onKb && kb?.slug) out.push({ label: kb.slug });
    // Changes: "feature-refunds / Changes / Merge into main".
    else if (envId && pathname.endsWith('/merge')) {
      const into = environments?.find((e) => e.id === target) ?? environments?.find((e) => e.isDefault && e.id !== envId);
      if (into) out.push({ label: `Merge into ${into.name}` });
    }
    return out;
  }, [pathname, orgId, projectId, envId, agentId, childAgentId, toolId, functionId, skillId, modelConfigId, conversationId, org, project, env, agents, tools, functions, skills, models, tab, target, onKb, kb, environments, modelsCrumbs, obsCrumbs]);

  const visible = crumbs.slice(-max);
  if (visible.length === 0) return null;
  // Responsive collapse (CSS-only, so SSR is right): ≥ lg shows the design's last-3 crumbs exactly;
  // sm…lg folds the first of them into a "…" menu; < sm keeps only the current page. The "…" menu
  // lists every crumb before the current one (the full chain, incl. those the design never shows).
  const n = visible.length;
  // Breakpoint from which visible crumb i is shown.
  const from = (i: number): 'lg' | 'sm' | null => (n - i === 3 ? 'lg' : n - i === 2 ? 'sm' : null);
  // Literal class names (Tailwind only generates what it can find in the source).
  const SHOW = {
    flex: { lg: 'hidden lg:flex', sm: 'hidden sm:flex', all: 'flex' },
    inline: { lg: 'hidden lg:inline', sm: 'hidden sm:inline', all: 'inline' }
  } as const;
  const show = (bp: 'lg' | 'sm' | null, display: 'flex' | 'inline') => SHOW[display][bp ?? 'all'];
  const firstFrom = from(0);
  const menuCrumbs = crumbs.slice(0, -1);

  return (
    <nav aria-label='Breadcrumb' className='flex min-w-0 items-center gap-2 text-body'>
      {firstFrom && menuCrumbs.length > 0 && (
        <span className={`flex shrink-0 items-center gap-2 ${firstFrom === 'lg' ? 'lg:hidden' : 'sm:hidden'}`}>
          <Dropdown
            trigger={['click']}
            placement='bottomLeft'
            menu={{
              items: menuCrumbs.map((c, i) => ({
                key: `${i}`,
                label: c.href ? <Link href={c.href}>{c.label}</Link> : c.label,
                disabled: !c.href
              }))
            }}
          >
            <button
              type='button'
              aria-label='Show full breadcrumb path'
              className='text-ink-4 hover:text-ink hover:bg-hover-wash flex h-6 items-center rounded-tag px-1 transition-colors'
            >
              <Icons.moreHorizontal size={16} />
            </button>
          </Dropdown>
          <span className='text-ink-6'>/</span>
        </span>
      )}
      {visible.map((c, i) => {
        const last = i === n - 1;
        return (
          <span
            key={`${c.label}-${i}`}
            className={`${show(from(i), 'flex')} min-w-0 items-center gap-2 ${last ? 'shrink' : 'shrink-[2]'}`}
          >
            {i > 0 && <span className={`text-ink-6 ${show(from(i - 1), 'inline')}`}>/</span>}
            {last || !c.href ? (
              <span className={last ? 'text-ink truncate font-medium' : 'text-ink-4 truncate'} aria-current={last ? 'page' : undefined}>
                {c.label}
              </span>
            ) : (
              <Link href={c.href} className='text-ink-4 hover:text-ink truncate transition-colors'>
                {c.label}
              </Link>
            )}
          </span>
        );
      })}
    </nav>
  );
}
