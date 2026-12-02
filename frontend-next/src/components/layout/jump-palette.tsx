'use client';

/**
 * "Search or jump to… ⌘K" — the topbar search field from the redesign's `Topbar.dc.html`.
 * A navigation palette (cmdk via the shadcn `CommandDialog`) over destinations the app already
 * knows: the current environment's sections, its agents and tools, the project's environments
 * and the org's projects — all from queries the shell/list pages already cache. It's jump-to, not
 * full-text search: the backend has no search endpoint (listed as a gap).
 */

import { Icons } from '@/components/icons';
import { usePlatformScope } from '@/components/layout/use-platform-scope';
import {
  Command,
  CommandDialog,
  CommandEmpty,
  CommandGroup,
  CommandInput,
  CommandItem,
  CommandList
} from '@/components/ui/command';
import { agentsQueryOptions } from '@/features/platform/agents/api/queries';
import { toolsQueryOptions } from '@/features/platform/tools/api/queries';
import { useQuery } from '@tanstack/react-query';
import { useRouter } from 'next/navigation';
import * as React from 'react';
import { VcsMark } from '@/components/icons/type-icons';

export function JumpPalette() {
  const router = useRouter();
  const [open, setOpen] = React.useState(false);
  const { orgId, navProjectId: projectId, navEnvId, projects, environments, navProject } = usePlatformScope();
  const { data: agents } = useQuery({
    ...agentsQueryOptions(navEnvId ?? ''),
    enabled: open && !!navEnvId
  });
  const { data: tools } = useQuery({
    ...toolsQueryOptions(navEnvId ?? ''),
    enabled: open && !!navEnvId
  });

  React.useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key.toLowerCase() === 'k' && (e.metaKey || e.ctrlKey)) {
        e.preventDefault();
        setOpen((o) => !o);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  const go = (href: string) => {
    setOpen(false);
    router.push(href);
  };

  const envBase =
    orgId && projectId && navEnvId ? `/orgs/${orgId}/projects/${projectId}/env/${navEnvId}` : null;
  const sections: Array<[string, string, (typeof Icons)['agents']]> = envBase
    ? [
        ['Overview', envBase, Icons.dashboard],
        ['Agents', `${envBase}/agents`, Icons.agents],
        ['Tools', `${envBase}/tools`, Icons.toolsCrossed],
        ['Functions', `${envBase}/functions`, Icons.functions],
        ['Skills', `${envBase}/skills`, Icons.skills],
        ['Knowledge', `${envBase}/knowledge-bases`, Icons.bookOpen],
        ['Variables', `${envBase}/variables`, Icons.braces],
        ['Webhooks', `${envBase}/webhooks`, Icons.webhook],
        ['Conversations', `${envBase}/conversations`, Icons.messages],
        ['Tool calls', `${envBase}/tool-calls`, Icons.terminal],
        ['Changes', `${envBase}/merge`, Icons.arrowMerge]
      ]
    : [];
  const projBase = orgId && projectId ? `/orgs/${orgId}/projects/${projectId}` : null;
  const projectPages: Array<[string, string, (typeof Icons)['agents']]> = projBase
    ? [
        ['Models & data', `${projBase}/models`, Icons.models],
        ['Integrations', `${projBase}/integrations`, Icons.supportAgent],
        ['Observability', `${projBase}/observability`, Icons.monitoring]
      ]
    : [];

  return (
    <>
      <button
        type='button'
        onClick={() => setOpen(true)}
        className='border-border bg-surface-subtle text-ink-5 hover:border-border-strong hidden h-8 w-[280px] items-center gap-2 rounded-button border px-2.5 text-body transition-colors lg:flex'
      >
        <Icons.search size={17} />
        <span className='flex-1 text-left'>Search or jump to…</span>
        <span className='ap-kbd'>⌘K</span>
      </button>
      {/* < lg: the same palette behind a bare 20px icon (matches the topbar's other icons). */}
      <button
        type='button'
        onClick={() => setOpen(true)}
        aria-label='Search or jump to…'
        title='Search or jump to… (⌘K)'
        className='text-ink-3 hover:text-ink flex size-5 items-center justify-center rounded-xs transition-colors lg:hidden'
      >
        <Icons.search size={20} />
      </button>
      <CommandDialog
        open={open}
        onOpenChange={setOpen}
        title='Jump to'
        description='Jump to a page, agent or tool'
      >
        <Command>
          <CommandInput placeholder='Jump to a page, agent, tool or environment…' />
          <CommandList>
            <CommandEmpty>No matches.</CommandEmpty>
            {sections.length > 0 && (
              <CommandGroup heading='This environment'>
                {sections.map(([label, href, Icon]) => (
                  <CommandItem key={href} value={`page ${label}`} onSelect={() => go(href)}>
                    <Icon size={16} />
                    {label}
                  </CommandItem>
                ))}
              </CommandGroup>
            )}
            {projectPages.length > 0 && (
              <CommandGroup heading='This project'>
                {projectPages.map(([label, href, Icon]) => (
                  <CommandItem key={href} value={`page ${label}`} onSelect={() => go(href)}>
                    <Icon size={16} />
                    {label}
                  </CommandItem>
                ))}
              </CommandGroup>
            )}
            {envBase && agents && agents.length > 0 && (
              <CommandGroup heading='Agents'>
                {agents.map((a) => (
                  <CommandItem
                    key={a.id}
                    value={`agent ${a.name} ${a.slug}`}
                    onSelect={() => go(`${envBase}/agents/${a.id}`)}
                  >
                    <Icons.agents size={16} />
                    {a.name}
                    <span className='text-ink-5 ml-auto font-mono text-caption'>{a.slug}</span>
                  </CommandItem>
                ))}
              </CommandGroup>
            )}
            {envBase && tools && tools.length > 0 && (
              <CommandGroup heading='Tools'>
                {tools.map((t) => (
                  <CommandItem
                    key={t.id}
                    value={`tool ${t.slug}`}
                    onSelect={() => go(`${envBase}/tools/${t.id}`)}
                  >
                    <Icons.tools size={16} />
                    <span className='font-mono text-xs'>{t.slug}</span>
                  </CommandItem>
                ))}
              </CommandGroup>
            )}
            {orgId && projectId && environments && environments.length > 0 && (
              <CommandGroup heading='Environments'>
                {environments.map((e) => (
                  <CommandItem
                    key={e.id}
                    value={`environment ${e.name} ${e.branchName ?? ''}`}
                    onSelect={() => go(`/orgs/${orgId}/projects/${projectId}/env/${e.id}`)}
                  >
                    <VcsMark project={navProject} size={16} />
                    <span className='font-mono text-xs'>{e.name}</span>
                  </CommandItem>
                ))}
              </CommandGroup>
            )}
            {orgId && projects && projects.length > 0 && (
              <CommandGroup heading='Projects'>
                {projects.map((p) => (
                  <CommandItem
                    key={p.id}
                    value={`project ${p.name}`}
                    onSelect={() => go(`/orgs/${orgId}/projects/${p.id}`)}
                  >
                    <Icons.projects size={16} />
                    {p.name}
                  </CommandItem>
                ))}
              </CommandGroup>
            )}
            {orgId && (
              <CommandGroup heading='Organization'>
                <CommandItem value='org overview' onSelect={() => go(`/orgs/${orgId}`)}>
                  <Icons.org size={16} />
                  Organization overview
                </CommandItem>
                <CommandItem
                  value='org settings api keys sso github audit'
                  onSelect={() => go(`/orgs/${orgId}/settings`)}
                >
                  <Icons.settings size={16} />
                  Settings
                </CommandItem>
              </CommandGroup>
            )}
          </CommandList>
        </Command>
      </CommandDialog>
    </>
  );
}
