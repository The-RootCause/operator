'use client';

import { Icons } from '@/components/icons';
import { SidebarVariantContext, useSidebarState } from '@/components/layout/sidebar-state';
import { initialsOf, usePlatformScope } from '@/components/layout/use-platform-scope';
import { Tooltip, TooltipContent, TooltipTrigger } from '@/components/ui/tooltip';
import { getEnvironments } from '@/features/platform/environments/api/service';
import type { MenuProps } from 'antd';
import { Dropdown } from 'antd';
import Link from 'next/link';
import { usePathname, useRouter } from 'next/navigation';
import * as React from 'react';
import { VcsMark } from '@/components/icons/type-icons';
import {
  ENV_SECTIONS,
  useAheadBy,
  usePopupContainer,
  useRailBehaviour
} from './platform-sidebar-hooks';

/** Sidebar header controls: rail tooltip, collapse toggle, brand row, project switcher, branch pill. */

/** Label tooltip shown only while the sidebar is the icon rail. */
export function RailTip({
  label,
  children
}: {
  label: React.ReactNode;
  children: React.ReactElement;
}) {
  const on = useRailBehaviour();
  return (
    <Tooltip disabled={!on}>
      <TooltipTrigger render={children} />
      <TooltipContent side='right' sideOffset={10}>
        {label}
      </TooltipContent>
    </Tooltip>
  );
}

const TOGGLE_BTN =
  'text-ink-4 hover:text-ink hover:bg-hover-wash flex size-[26px] shrink-0 items-center justify-center rounded-nav transition-colors';

function SidebarToggle() {
  const { isRail, toggle, setMobileOpen } = useSidebarState();
  const variant = React.useContext(SidebarVariantContext);
  const isMac = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform);
  if (variant === 'drawer') {
    return (
      <button
        type='button'
        aria-label='Close navigation'
        className={TOGGLE_BTN}
        onClick={() => setMobileOpen(false)}
      >
        <Icons.close size={18} />
      </button>
    );
  }
  const label = isRail ? 'Expand sidebar' : 'Collapse sidebar';
  return (
    <Tooltip>
      <TooltipTrigger
        render={
          <button
            type='button'
            aria-label={label}
            aria-keyshortcuts='Meta+B Control+B'
            className={TOGGLE_BTN}
            onClick={toggle}
          >
            <Icons.panelClose size={18} className='rail:hidden' />
            <Icons.panelOpen size={18} className='rail:block hidden' />
          </button>
        }
      />
      <TooltipContent side='right' sideOffset={8}>
        {label}
        <span className='ap-kbd' data-slot='kbd'>
          {isMac ? '⌘B' : 'Ctrl B'}
        </span>
      </TooltipContent>
    </Tooltip>
  );
}

export function BrandRow({ orgId }: { orgId?: string }) {
  return (
    <div className='rail:flex-col rail:gap-2 rail:px-0 rail:pb-3 flex items-center gap-2 pt-[18px] pr-3 pb-3.5 pl-[18px]'>
      <Link
        href={orgId ? `/orgs/${orgId}` : '/'}
        className='text-ink flex min-w-0 flex-1 items-center gap-2.5'
        aria-label='Agent Platform'
      >
        <span className='bg-inverse text-inverse-foreground flex size-[26px] shrink-0 items-center justify-center rounded-button text-lg leading-none font-semibold tracking-tight italic'>
          a
        </span>
        <span className='rail:hidden truncate text-sm font-semibold tracking-snug'>
          Agent Platform
        </span>
      </Link>
      <SidebarToggle />
    </div>
  );
}

export function ProjectSwitcher() {
  const router = useRouter();
  const { orgId, navProjectId: projectId, org, projects, navProject: project } = usePlatformScope();
  const rail = useRailBehaviour();
  const getPopupContainer = usePopupContainer();
  if (!orgId) return null;

  function goToProject(newProjectId: string) {
    const fallback = () => router.push(`/orgs/${orgId}/projects/${newProjectId}`);
    getEnvironments(newProjectId)
      .then((envs) => {
        const target = envs.find((e) => e.isDefault) ?? envs[0];
        if (target) router.push(`/orgs/${orgId}/projects/${newProjectId}/env/${target.id}`);
        else fallback();
      })
      .catch(fallback);
  }

  const items: MenuProps['items'] = [
    ...(projects && projects.length > 0
      ? [
          {
            key: 'projects-group',
            type: 'group' as const,
            label: 'Projects',
            children: projects.map((p) => ({
              key: `p:${p.id}`,
              label: (
                <span className='flex items-center gap-2'>
                  <span className='bg-brand-soft text-brand-text flex size-5 items-center justify-center rounded-badge text-2xs font-semibold'>
                    {initialsOf(p.name)}
                  </span>
                  {p.name}
                  {p.id === projectId && <Icons.check size={14} className='text-primary ml-auto' />}
                </span>
              ),
              onClick: () => goToProject(p.id)
            }))
          },
          { type: 'divider' as const, key: 'd1' }
        ]
      : []),
    {
      key: 'all-projects',
      icon: <Icons.projects size={14} />,
      label: 'All projects',
      onClick: () => router.push(`/orgs/${orgId}/projects`)
    },
    {
      key: 'org',
      icon: <Icons.org size={14} />,
      label: org?.name ? `${org.name} overview` : 'Organization overview',
      onClick: () => router.push(`/orgs/${orgId}`)
    }
  ];

  const title = project?.name ?? org?.name ?? 'Loading…';
  const subtitle = project ? org?.name : projectId ? '' : 'Select a project';

  return (
    <RailTip label={subtitle ? `${title} · ${subtitle}` : title}>
      <Dropdown
        trigger={['click']}
        menu={{ items }}
        placement={rail ? 'rightTop' : 'bottomLeft'}
        getPopupContainer={getPopupContainer}
      >
        <button
          type='button'
          aria-label={`Switch project (current: ${title})`}
          className='border-border bg-surface-subtle hover:border-border-strong rail:w-9 rail:p-1 mx-3 flex w-[calc(100%-24px)] items-center gap-2.5 rounded-input border px-2.5 py-2 text-left transition-colors'
        >
          <span className='bg-brand-tile text-brand-tile-foreground flex size-[26px] shrink-0 items-center justify-center rounded-nav text-caption font-semibold'>
            {initialsOf(project?.name ?? org?.name)}
          </span>
          <span className='rail:hidden flex min-w-0 flex-1 flex-col gap-px'>
            <span className='text-ink truncate text-body font-medium'>{title}</span>
            {subtitle ? <span className='text-ink-4 truncate text-caption'>{subtitle}</span> : null}
          </span>
          <Icons.chevronsUpDown
            size={18}
           
            className='rail:hidden text-ink-4 shrink-0'
          />
        </button>
      </Dropdown>
    </RailTip>
  );
}

export function BranchPill() {
  const router = useRouter();
  const pathname = usePathname();
  const { orgId, navProjectId: projectId, environments, navEnv, navProject } = usePlatformScope();
  const aheadBy = useAheadBy();
  const rail = useRailBehaviour();
  const getPopupContainer = usePopupContainer();
  if (!orgId || !projectId) return null;

  function switchTo(newEnvId: string) {
    const base = `/orgs/${orgId}/projects/${projectId}/env/`;
    let section = '';
    if (pathname.startsWith(base)) {
      const rest = pathname.slice(base.length).split('/');
      if (rest[1] && ENV_SECTIONS.has(rest[1])) section = `/${rest[1]}`;
    }
    router.push(`${base}${newEnvId}${section}`);
  }

  // Design: "prod" on main, "1 ahead" on a feature branch. The backend has no production flag, so
  // the default environment says "default"; other environments show their real ahead-count.
  const note = navEnv
    ? navEnv.isDefault
      ? 'default'
      : aheadBy !== undefined && aheadBy > 0
        ? `${aheadBy} ahead`
        : navEnv.isProtected
          ? 'protected'
          : ''
    : '';

  const items: MenuProps['items'] = [
    {
      key: 'envs',
      type: 'group',
      label: 'Environments',
      children: (environments ?? []).map((e) => ({
        key: e.id,
        label: (
          <span className='flex items-center gap-2'>
            <VcsMark project={navProject} size={14} className='text-brand' />
            <span className='font-mono text-xs'>{e.name}</span>
            {e.isDefault && <span className='text-ink-5 text-caption'>default</span>}
            {e.id === navEnv?.id && <Icons.check size={14} className='text-primary ml-auto' />}
          </span>
        ),
        onClick: () => switchTo(e.id)
      }))
    },
    { type: 'divider', key: 'd' },
    {
      key: 'all',
      icon: <Icons.hierarchy size={14} />,
      label: 'Manage environments',
      onClick: () => router.push(`/orgs/${orgId}/projects/${projectId}`)
    }
  ];

  return (
    <RailTip label={`${navEnv?.name ?? 'Environment'}${note ? ` · ${note}` : ''}`}>
      <Dropdown
        trigger={['click']}
        menu={{ items, selectedKeys: navEnv ? [navEnv.id] : [] }}
        placement={rail ? 'rightTop' : 'bottomLeft'}
        getPopupContainer={getPopupContainer}
      >
        <button
          type='button'
          aria-label={`Switch environment (current: ${navEnv?.name ?? 'none'})`}
          className='bg-inverse text-inverse-foreground rail:w-9 rail:justify-center rail:px-0 mx-3 mt-2 mb-1.5 flex w-[calc(100%-24px)] items-center gap-2 rounded-input px-2.5 py-[9px] text-left'
          title={!rail && navEnv?.branchName ? `Branch: ${navEnv.branchName}` : undefined}
        >
          <VcsMark project={navProject} size={17} className='text-brand-bright' />
          <span className='rail:hidden min-w-0 flex-1 truncate font-mono text-xs'>
            {navEnv?.name ?? '—'}
          </span>
          {note && <span className='rail:hidden text-inverse-muted text-caption'>{note}</span>}
          <Icons.chevronDown size={16} className='rail:hidden text-ink-4 shrink-0' />
        </button>
      </Dropdown>
    </RailTip>
  );
}
