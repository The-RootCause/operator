'use client';

import PageContainer from '@/components/layout/page-container';
import { Icons } from '@/components/icons';
import { SectionCard } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import { environmentQueryOptions } from '@/features/platform/environments/api/queries';
import { environmentVariablesQueryOptions } from '../api/queries';
import { useEnvironmentVariableDrawer } from './environment-variable-drawer';
import { EnvironmentVariablesMatrix } from './environment-variables-table';
import { ImportEnvButton } from './import-env-button';
import { stateVariablesQueryOptions } from '@/features/platform/state-variables/api/queries';
import { useStateVariableDrawer } from '@/features/platform/state-variables/components/state-variable-drawer';
import { StateVariablesTable } from '@/features/platform/state-variables/components/state-variables-table';
import { StateSuggestionsCard } from '@/features/platform/state-variables/components/state-suggestions-card';
import { useQuery } from '@tanstack/react-query';
import { Skeleton } from 'antd';
import Link from 'next/link';
import { parseAsStringEnum, useQueryState } from 'nuqs';
import * as React from 'react';

const TABS = ['env', 'state', 'inputs'] as const;
type VariablesTab = (typeof TABS)[number];

/**
 * Variables page. Owns its own `PageContainer` (the route file only resolves params)
 * because the header action depends on the active tab and the create/edit modals are local state.
 *
 * The page's three namespaces are now underline tabs (`?tab=` via nuqs, linkable):
 * - **Environment** — `vars.*`, rendered as a key × environment comparison matrix with a detail
 *   panel (see `environment-variables-table.tsx` for what's compared and how references are found).
 * - **Conversation state** — the declared `state.*` registry (`state-variables` feature, unchanged
 *   CRUD, restyled table).
 * - **Tool inputs** — read-only explainer for `input.*`, which is defined per tool by its JSON
 *   Schema and isn't stored here (links to the Tools page).
 *
 * Supersedes the earlier "both namespaces stacked as two Cards + a namespace overview card" layout;
 * the overview copy now lives in the Tool inputs tab.
 */
export function EnvironmentVariablesView({
  orgId,
  projectId,
  envId
}: {
  orgId: string;
  projectId: string;
  envId: string;
}) {
  const [tab, setTab] = useQueryState('tab', parseAsStringEnum<VariablesTab>([...TABS]).withDefault('env'));
  const { data: env } = useQuery(environmentQueryOptions(envId));
  const { data: vars } = useQuery(environmentVariablesQueryOptions(envId));
  const { data: stateVars } = useQuery(stateVariablesQueryOptions(envId));

  const varDrawer = useEnvironmentVariableDrawer({ envId, envName: env?.name });
  const stateVariableDrawer = useStateVariableDrawer({ envId });

  const headerAction =
    tab === 'env' ? (
      <>
        <ImportEnvButton envId={envId} envName={env?.name} />
        {varDrawer.trigger}
      </>
    ) : tab === 'state' ? (
      stateVariableDrawer.trigger
    ) : null;

  const header = (
    <>
      <div className='flex flex-wrap items-end justify-between gap-x-4 gap-y-3'>
        <div className='flex min-w-0 flex-col gap-2'>
          <h2 className='text-ink text-display leading-none font-semibold tracking-tight'>Variables</h2>
          <div className='text-ink-3 text-body'>Values your tools and instructions can reference.</div>
        </div>
        {headerAction && <div className='flex shrink-0 items-center gap-2'>{headerAction}</div>}
      </div>
      <VariablesTabs
        tab={tab}
        onTab={(t) => void setTab(t)}
        envCount={vars?.length}
        stateCount={stateVars?.length}
      />
    </>
  );

  return (
    <PageContainer>
      {tab === 'env' ? (
        <React.Suspense
          fallback={
            <div className='flex flex-col gap-[18px]'>
              {header}
              <Skeleton active paragraph={{ rows: 5 }} />
            </div>
          }
        >
          <EnvironmentVariablesMatrix
            orgId={orgId}
            projectId={projectId}
            envId={envId}
            header={header}
            onCreate={varDrawer.openCreate}
          />
        </React.Suspense>
      ) : (
        <div className='flex flex-col gap-[18px]'>
          {header}
          {tab === 'state' && (
            <div className='flex flex-col gap-4'>
              <p className='text-ink-4 max-w-3xl text-body leading-5'>
                Declares what a conversation&apos;s <span className='font-mono'>{'{{state.*}}'}</span> is expected to
                carry. A default value here is seeded into every new conversation&apos;s state from turn one — it
                does not change any conversation already in progress. A JavaScript tool can still{' '}
                <span className='font-mono'>state.set</span> an undeclared key at runtime. Declarations are versioned
                in <span className='font-mono'>state/variables.yaml</span> with the rest of the environment&apos;s
                definitions.
              </p>
              <React.Suspense fallback={<Skeleton active paragraph={{ rows: 4 }} />}>
                <StateVariablesTable envId={envId} onEdit={stateVariableDrawer.openEdit} />
              </React.Suspense>
              {/* Own boundary: hides itself while loading or if the suggestions endpoint fails. */}
              <StateSuggestionsCard envId={envId} />
            </div>
          )}
          {tab === 'inputs' && <NamespaceOverview orgId={orgId} projectId={projectId} envId={envId} />}
        </div>
      )}

      {varDrawer.drawer}
      {stateVariableDrawer.drawer}
    </PageContainer>
  );
}

/** Underline tabs: blue active rule + icon, pill counts (not the shared mono `SubNav`). */
function VariablesTabs({
  tab,
  onTab,
  envCount,
  stateCount
}: {
  tab: VariablesTab;
  onTab: (t: VariablesTab) => void;
  envCount?: number;
  stateCount?: number;
}) {
  const items: { key: VariablesTab; label: string; icon: React.ReactNode; badge?: React.ReactNode }[] = [
    { key: 'env', label: 'Environment', icon: <Icons.braces size={17} />, badge: envCount },
    { key: 'state', label: 'Conversation state', icon: <Icons.database size={17} />, badge: stateCount },
    { key: 'inputs', label: 'Tool inputs', icon: <Icons.cornerDownRight size={17} />, badge: 'read-only' }
  ];
  return (
    <nav className='border-border text-ink-3 flex items-center gap-6 border-b text-body max-lg:overflow-x-auto max-lg:[scrollbar-width:none]'>
      {items.map((it) => {
        const active = tab === it.key;
        return (
          <button
            key={it.key}
            type='button'
            onClick={() => onTab(it.key)}
            className={cn(
              '-mb-px flex shrink-0 items-center gap-1.5 border-b-2 pb-2.5 whitespace-nowrap transition-colors',
              active ? 'border-primary text-ink font-medium' : 'hover:text-ink border-transparent'
            )}
          >
            <span className={cn('flex', active && 'text-primary')}>{it.icon}</span>
            {it.label}
            {it.badge != null && (
              <span
                className={cn(
                  'rounded-full px-1.5 text-caption font-normal',
                  active ? 'bg-primary-soft text-primary-text' : 'bg-sidebar'
                )}
              >
                {it.badge}
              </span>
            )}
          </button>
        );
      })}
    </nav>
  );
}

/**
 * The three-namespace explainer (formerly a card above both tables). `input.*` has nothing to list
 * here — it's each tool's own JSON Schema — so this tab is the honest "read-only" version of the
 * design's Tool inputs tab, pointing at where those are actually edited.
 */
function NamespaceOverview({ orgId, projectId, envId }: { orgId: string; projectId: string; envId: string }) {
  const rows = [
    {
      ns: 'vars.<key>',
      body: 'Human-managed, environment-scoped values — the Environment tab. Edit freely; secrets are never shown again after saving.'
    },
    {
      ns: 'state.<key>',
      body: "Conversation-scoped and mutable at runtime — set during a live conversation by a JavaScript tool's state.set. Expected keys, types and defaults are declared in the Conversation state tab."
    },
    {
      ns: 'input.<name>',
      body: "This call's model-supplied arguments, defined per tool by that tool's own JSON Schema — not environment-scoped, so not editable here."
    }
  ];
  return (
    <SectionCard
      title='How references resolve'
      description='Every tool and agent call resolves {{…}} references from three namespaces.'
      action={
        <Link
          href={`/orgs/${orgId}/projects/${projectId}/env/${envId}/tools`}
          className='text-primary hover:text-primary-hover inline-flex items-center gap-1 font-medium'
        >
          Manage tool inputs <Icons.arrowRight size={14} />
        </Link>
      }
      flush
    >
      {rows.map((r) => (
        <div key={r.ns} className='border-border grid grid-cols-[160px_1fr] gap-4 border-b px-5 py-3.5 last:border-b-0'>
          <span className='bg-brand-soft text-brand-text self-start justify-self-start rounded-tag px-1.5 py-0.5 font-mono text-xs'>
            {r.ns}
          </span>
          <span className='text-ink-3 text-body leading-5'>{r.body}</span>
        </div>
      ))}
    </SectionCard>
  );
}
