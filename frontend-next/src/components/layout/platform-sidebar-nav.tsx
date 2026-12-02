'use client';

import { Icons } from '@/components/icons';
import { useSidebarState } from '@/components/layout/sidebar-state';
import { initialsOf, usePlatformScope } from '@/components/layout/use-platform-scope';
import { signOut } from '@/lib/platform-api/auth-client';
import { startThemeTransition } from '@/lib/theme-transition';
import { cn } from '@/lib/utils';
import { Dropdown } from 'antd';
import { useTheme } from 'next-themes';
import Link from 'next/link';
import { usePathname } from 'next/navigation';
import * as React from 'react';
import { BranchPill, BrandRow, ProjectSwitcher, RailTip } from './platform-sidebar-controls';
import {
  useAheadBy,
  useNavCounts,
  usePopupContainer,
  useRailBehaviour,
  type NavGroup,
  type NavItem
} from './platform-sidebar-hooks';

/** Sidebar body: nav links, user footer, and the composed `SidebarBody` (shared by rail and drawer). */

function NavLink({ item, active }: { item: NavItem; active: boolean }) {
  const Icon = item.icon;
  const { setMobileOpen } = useSidebarState();
  const hasCount = item.count !== undefined;
  return (
    <RailTip
      label={
        <>
          {item.label}
          {hasCount && <span className='opacity-70'>{item.count}</span>}
        </>
      }
    >
      <Link
        href={item.href}
        aria-label={item.label}
        aria-current={active ? 'page' : undefined}
        onClick={() => setMobileOpen(false)}
        className={cn(
          'rail:justify-center rail:px-[9px] relative flex items-center gap-2.5 rounded-nav px-2.5 py-1.5 text-body transition-colors',
          active
            ? 'bg-sidebar-accent text-ink font-medium shadow-nav-active'
            : 'text-sidebar-foreground hover:text-ink hover:bg-hover-wash'
        )}
      >
        <Icon
          size={18}
         
          className={cn('shrink-0', active ? 'text-sidebar-primary' : 'text-ink-4')}
        />
        <span className='rail:hidden min-w-0 flex-1 truncate'>{item.label}</span>
        {hasCount && (
          <span className='rail:hidden text-ink-5 font-mono text-caption'>{item.count}</span>
        )}
        {/* Rail: the count as a small corner badge on the icon (nothing for 0). */}
        {hasCount && item.count! > 0 && (
          <span
            aria-hidden
            className='rail:flex bg-card text-ink-3 border-sidebar-border absolute top-0 right-0 hidden h-3.5 min-w-3.5 items-center justify-center rounded-full border px-0.5 font-mono text-3xs leading-none'
          >
            {item.count! > 99 ? '99+' : item.count}
          </span>
        )}
      </Link>
    </RailTip>
  );
}

function UserFooter({ email, name }: { email?: string; name?: string }) {
  const { theme, setTheme } = useTheme();
  const [mounted, setMounted] = React.useState(false);
  // oxlint-disable-next-line react/set-state-in-effect -- SSR hydration guard for next-themes
  React.useEffect(() => setMounted(true), []);
  const local = email?.split('@')[0] ?? '';
  const display = name?.trim() || local;
  const initials = initialsOf(display.replace(/[._]/g, ' ') || '?');
  const mode = mounted ? (theme ?? 'system') : 'system';
  const setMode = (m: string) => startThemeTransition(() => setTheme(m));
  const rail = useRailBehaviour();
  const getPopupContainer = usePopupContainer();

  return (
    <RailTip label={email ?? (display || 'Signed in')}>
      <Dropdown
        trigger={['click']}
        placement={rail ? 'rightBottom' : 'topLeft'}
        getPopupContainer={getPopupContainer}
        menu={{
          selectedKeys: [`theme:${mode}`],
          items: [
            {
              key: 'appearance',
              type: 'group',
              label: 'Appearance',
              children: [
                {
                  key: 'theme:light',
                  icon: <Icons.sun size={14} />,
                  label: 'Light',
                  onClick: () => setMode('light')
                },
                {
                  key: 'theme:dark',
                  icon: <Icons.moon size={14} />,
                  label: 'Dark',
                  onClick: () => setMode('dark')
                },
                {
                  key: 'theme:system',
                  icon: <Icons.laptop size={14} />,
                  label: 'System',
                  onClick: () => setMode('system')
                }
              ]
            },
            { type: 'divider', key: 'd' },
            {
              key: 'sign-out',
              icon: <Icons.logout size={14} />,
              label: 'Sign out',
              // `POST /auth/logout` (custom sign-in UI), then navigate to its returned redirect.
              onClick: () => void signOut()
            }
          ]
        }}
      >
        <button
          type='button'
          aria-label='Account menu'
          className='border-border hover:bg-hover-wash rail:justify-center rail:px-0 flex w-full items-center gap-2.5 border-t px-4 py-3 text-left'
        >
          <span className='bg-avatar text-avatar-foreground flex size-[26px] shrink-0 items-center justify-center rounded-full text-caption font-semibold'>
            {initials}
          </span>
          <span className='rail:hidden flex min-w-0 flex-1 flex-col gap-px'>
            <span className='text-ink truncate text-meta font-medium'>
              {display || 'Signed in'}
            </span>
            {email && <span className='text-ink-4 truncate text-caption'>{email}</span>}
          </span>
          <Icons.moreHorizontal
            size={18}
           
            className='rail:hidden text-ink-4 shrink-0'
          />
        </button>
      </Dropdown>
    </RailTip>
  );
}

export function SidebarBody({ userEmail, userName }: { userEmail?: string; userName?: string }) {
  const pathname = usePathname();
  const { orgId, navProjectId: projectId, navEnvId, environments } = usePlatformScope();
  const counts = useNavCounts(projectId, navEnvId);
  const aheadBy = useAheadBy();

  const groups = React.useMemo<NavGroup[]>(() => {
    if (!orgId) return [];
    const orgBase = `/orgs/${orgId}`;
    const out: NavGroup[] = [];
    if (projectId) {
      const projBase = `${orgBase}/projects/${projectId}`;
      if (navEnvId) {
        const envBase = `${projBase}/env/${navEnvId}`;
        out.push(
          {
            label: 'Build',
            items: [
              {
                key: 'overview',
                label: 'Overview',
                href: envBase,
                icon: Icons.dashboard,
                exact: true
              },
              {
                key: 'agents',
                label: 'Agents',
                href: `${envBase}/agents`,
                icon: Icons.agents,
                count: counts.agents
              },
              {
                key: 'tools',
                label: 'Tools',
                href: `${envBase}/tools`,
                icon: Icons.toolsCrossed,
                count: counts.tools
              },
              {
                key: 'functions',
                label: 'Functions',
                href: `${envBase}/functions`,
                icon: Icons.functions,
                count: counts.functions
              },
              {
                key: 'skills',
                label: 'Skills',
                href: `${envBase}/skills`,
                icon: Icons.skills,
                count: counts.skills
              },
              {
                key: 'kb',
                label: 'Knowledge',
                href: `${envBase}/knowledge-bases`,
                icon: Icons.bookOpen,
                count: counts.kbSources
              },
              {
                key: 'vars',
                label: 'Variables',
                href: `${envBase}/variables`,
                icon: Icons.braces,
                count: counts.vars
              },
              {
                key: 'webhooks',
                label: 'Webhooks',
                href: `${envBase}/webhooks`,
                icon: Icons.webhook,
                count: counts.webhooks
              }
            ]
          },
          {
            label: 'Observe',
            items: [
              {
                key: 'conv',
                label: 'Conversations',
                href: `${envBase}/conversations`,
                icon: Icons.messages,
                count: counts.conversations
              },
              {
                key: 'calls',
                label: 'Tool calls',
                href: `${envBase}/tool-calls`,
                icon: Icons.terminal,
                count: counts.toolCalls
              }
            ]
          },
          {
            label: 'Ship',
            items: [
              {
                key: 'merge',
                label: 'Changes',
                href: `${envBase}/merge`,
                icon: Icons.arrowMerge,
                count: aheadBy ? aheadBy : undefined
              },
              {
                key: 'envs',
                label: 'Environments',
                href: projBase,
                icon: Icons.sitemap,
                count: environments?.length,
                exact: true
              }
            ]
          }
        );
      } else {
        out.push({
          label: 'Ship',
          items: [
            {
              key: 'envs',
              label: 'Environments',
              href: projBase,
              icon: Icons.sitemap,
              count: environments?.length,
              exact: true
            }
          ]
        });
      }
      out.push({
        label: 'Project',
        // Design: Project → Models, Settings. There is no project settings page (the backend has
        // none); the entry is the org settings page (API keys / SSO / GitHub / audit log), so it's
        // labelled "Org settings" rather than a "Settings" under PROJECT that silently opened org
        // settings. Org overview and the projects list stay reachable from the switcher.
        items: [
          {
            key: 'models',
            label: 'Models',
            href: `${projBase}/models`,
            icon: Icons.models,
            count: counts.models
          },
          {
            key: 'integrations',
            label: 'Integrations',
            href: `${projBase}/integrations`,
            icon: Icons.supportAgent
          },
          {
            key: 'observability',
            label: 'Observability',
            href: `${projBase}/observability`,
            icon: Icons.monitoring,
            count: counts.observability
          },
          {
            key: 'settings',
            label: 'Org settings',
            href: `${orgBase}/settings`,
            icon: Icons.settings
          }
        ]
      });
      return out;
    }
    out.push({
      label: 'Organization',
      items: [
        { key: 'org', label: 'Overview', href: orgBase, icon: Icons.org, exact: true },
        {
          key: 'projects',
          label: 'Projects',
          href: `${orgBase}/projects`,
          icon: Icons.projects,
          exact: true
        },
        { key: 'settings', label: 'Settings', href: `${orgBase}/settings`, icon: Icons.settings }
      ]
    });
    return out;
  }, [orgId, projectId, navEnvId, environments, counts, aheadBy]);

  const isActive = (item: NavItem) =>
    item.exact
      ? pathname === item.href
      : pathname === item.href || pathname.startsWith(`${item.href}/`);

  return (
    <>
      <BrandRow orgId={orgId} />
      <ProjectSwitcher />
      <BranchPill />
      <nav
        aria-label='Main'
        className='flex min-h-0 flex-1 flex-col gap-3.5 overflow-x-hidden overflow-y-auto px-3 py-2.5'
      >
        {groups.map((g, i) => (
          <div key={g.label} className='flex flex-col gap-px'>
            <div className='rail:hidden text-ink-5 px-2.5 pb-1 text-2xs font-medium tracking-wider uppercase'>
              {g.label}
            </div>
            {/* Rail: group labels become a hairline between groups. */}
            {i > 0 && (
              <div
                aria-hidden
                className='rail:block border-sidebar-border mx-1.5 mb-2 hidden border-t'
              />
            )}
            {g.items.map((it) => (
              <NavLink key={it.key} item={it} active={isActive(it)} />
            ))}
          </div>
        ))}
      </nav>
      <UserFooter email={userEmail} name={userName} />
    </>
  );
}
