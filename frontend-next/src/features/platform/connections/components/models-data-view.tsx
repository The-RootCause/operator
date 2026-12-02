'use client';

/**
 * "Models & data": the project's connections — language models, rerankers, vector
 * databases. Connected table (environment chips, last test, Manage / Fix) + the provider catalog
 * grouped by type. Clicking a catalog card opens the full-page wizard
 * (`models/connect/[type]/[provider]`); a connected one opens it in manage mode
 * (`models/connections/[id]`). Exact px from the design bundle's computed styles.
 *
 * Extrapolated (not in the design): the "Search providers" input, shown only once the catalog is
 * long (backend catalog grows to every LangChain4j provider); the empty Connected state; the
 * "Coming soon" treatment for `COMING_SOON` catalog entries.
 */

import { Icon, type GlyphName } from '@/components/icons';
import { ProviderTile } from '@/components/icons/provider-tile';
import { cn } from '@/lib/utils';
import { useQuery } from '@tanstack/react-query';
import Link from 'next/link';
import { usePathname, useRouter, useSearchParams } from 'next/navigation';
import * as React from 'react';
import { connectionCatalogQueryOptions, connectionsQueryOptions, modelConfigOptionsQueryOptions } from '../api/queries';
import { TYPE_LABELS, TYPE_SLUGS, type CatalogEntry, type ConnectionSummary, type ConnectionType } from '../types';
import { UtilityModelCard } from './utility-model-card';

type Tab = 'ALL' | ConnectionType;

const TABS: { value: Tab; label: string }[] = [
  { value: 'ALL', label: 'All' },
  { value: 'LANGUAGE_MODEL', label: 'Language models' },
  { value: 'RERANKER', label: 'Rerankers' },
  { value: 'VECTOR_DATABASE', label: 'Vector databases' }
];

const GROUPS: { type: ConnectionType; title: string; tagline: string }[] = [
  { type: 'LANGUAGE_MODEL', title: 'Language models', tagline: 'Generate replies and call tools' },
  { type: 'RERANKER', title: 'Rerankers', tagline: 'Re-order search results by relevance' },
  { type: 'VECTOR_DATABASE', title: 'Vector databases', tagline: 'Store and search knowledge embeddings' }
];

const TYPE_ICONS: Record<ConnectionType, GlyphName> = {
  LANGUAGE_MODEL: 'psychology',
  RERANKER: 'sort',
  VECTOR_DATABASE: 'database'
};

/** Above this many catalog cards in view, the (extrapolated) provider search appears. */
const SEARCH_THRESHOLD = 16;

function timeAgo(iso: string) {
  const s = Math.max(0, (Date.now() - new Date(iso).getTime()) / 1000);
  if (s < 60) return 'just now';
  if (s < 3600) return `${Math.floor(s / 60)}m ago`;
  if (s < 86400) return `${Math.floor(s / 3600)}h ago`;
  return `${Math.floor(s / 86400)}d ago`;
}

export function ModelsDataView({ orgId, projectId }: { orgId: string; projectId: string }) {
  const router = useRouter();
  const pathname = usePathname();
  const search = useSearchParams();
  const tabParam = search.get('type');
  const tab: Tab = TABS.some((t) => t.value === tabParam) ? (tabParam as Tab) : 'ALL';
  const setTab = (t: Tab) => {
    const sp = new URLSearchParams(search.toString());
    if (t === 'ALL') sp.delete('type');
    else sp.set('type', t);
    const qs = sp.toString();
    router.replace(qs ? `${pathname}?${qs}` : pathname, { scroll: false });
  };
  const [query, setQuery] = React.useState('');

  const { data: connections = [], isLoading: loadingConnections, error: connectionsError } = useQuery(connectionsQueryOptions(projectId));
  const { data: catalog = [], error: catalogError } = useQuery(connectionCatalogQueryOptions(projectId));

  const base = `/orgs/${orgId}/projects/${projectId}/models`;
  const visibleConnections = connections.filter((c) => tab === 'ALL' || c.type === tab);
  const visibleGroups = GROUPS.filter((g) => tab === 'ALL' || g.type === tab);
  const catalogInView = catalog.filter((c) => tab === 'ALL' || c.type === tab);
  const showSearch = catalogInView.length > SEARCH_THRESHOLD;
  const q = query.trim().toLowerCase();
  const matches = (c: CatalogEntry) => !q || c.name.toLowerCase().includes(q) || c.tagline.toLowerCase().includes(q);
  // Project defaults: say plainly when there's no default chat / embedding model, since new
  // agents / knowledge bases then start without one.
  const { data: modelOptions } = useQuery(modelConfigOptionsQueryOptions(projectId));
  const hasLanguageModels = connections.some((c) => c.type === 'LANGUAGE_MODEL');
  const missingDefaults = modelOptions
    ? [
        !modelOptions.some((o) => o.role === 'DEFAULT_CHAT') && modelOptions.some((o) => o.kind === 'CHAT')
          ? 'chat model (new agents start without a model)'
          : null,
        !modelOptions.some((o) => o.role === 'DEFAULT_EMBEDDING') && modelOptions.some((o) => o.kind === 'EMBEDDING')
          ? 'embedding model (new knowledge bases start without one)'
          : null
      ].filter((x): x is string => !!x)
    : [];
  const noChatModel = !!modelOptions && hasLanguageModels && !modelOptions.some((o) => o.kind === 'CHAT');
  const showDefaultsHint = (tab === 'ALL' || tab === 'LANGUAGE_MODEL') && hasLanguageModels && (missingDefaults.length > 0 || noChatModel);
  const hasReranker = connections.some((c) => c.type === 'RERANKER');
  const showRerankerHint = !hasReranker && (tab === 'ALL' || tab === 'RERANKER');

  return (
    <div className='flex flex-col gap-5 px-4 pt-[26px] pb-10 md:px-10'>
      {/* Below 2xl the search + tabs drop under the title so the description isn't squeezed into a
          narrow, wrapping column at 1280px. */}
      <div className='flex flex-col gap-4 2xl:flex-row 2xl:items-end 2xl:justify-between 2xl:gap-6'>
        <div className='flex max-w-[720px] flex-col gap-2'>
          <h1 className='text-display tracking-tight leading-none font-semibold'>Models &amp; data</h1>
          <p className='text-body text-ink-3 leading-normal'>
            The language models, rerankers and vector databases your agents use. Every connection is tested before it&apos;s
            saved.
          </p>
        </div>
        <div className='flex max-w-full shrink-0 flex-wrap items-center gap-3'>
          {showSearch && (
            <label className='bg-card border-border-strong focus-within:border-primary focus-within:ring-focus-ring flex h-[34px] w-[220px] max-w-full items-center gap-2 rounded-input border px-2.5 focus-within:ring-3'>
              <Icon name='search' size={17} className='text-ink-5 shrink-0' />
              <input
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder='Search providers'
                aria-label='Search providers'
                className='text-body placeholder:text-ink-5 min-w-0 flex-1 bg-transparent outline-none'
              />
            </label>
          )}
          <div role='tablist' className='bg-segmented-track flex max-w-full gap-1 overflow-x-auto rounded-input p-[3px] [scrollbar-width:none]'>
            {TABS.map((t) => (
              <button
                key={t.value}
                type='button'
                role='tab'
                aria-selected={tab === t.value}
                onClick={() => setTab(t.value)}
                className={cn(
                  'text-body rounded-nav px-3 py-1.5 whitespace-nowrap transition-colors',
                  tab === t.value ? 'bg-card text-ink font-medium shadow-sm' : 'text-ink-2 hover:text-ink'
                )}
              >
                {t.label}
              </button>
            ))}
          </div>
        </div>
      </div>

      {/* Connected */}
      <section className='flex flex-col gap-2.5'>
        <h2 className='text-title font-semibold'>Connected</h2>
        <div className='bg-card border-border overflow-x-auto rounded-card border'>
          {connectionsError ? (
            <div className='text-body text-danger flex items-center gap-2.5 px-[18px] py-4'>
              <Icon name='error' size={18} />
              Couldn&apos;t load connections. {(connectionsError as { message?: string }).message ?? ''}
            </div>
          ) : (
            <ConnectedTable rows={visibleConnections} base={base} loading={loadingConnections} />
          )}
          {showDefaultsHint && (
            <div className='bg-warning-soft border-surface-sunken text-body text-warning-text flex items-center gap-2.5 border-t px-[18px] py-3'>
              <Icon name='error' size={18} className='shrink-0' />
              <div className='flex-1'>
                {noChatModel
                  ? 'No chat model is connected, so agents have no model to reply with. Connect a language model below.'
                  : `No default ${missingDefaults.join(', and no default ')}. Open a connection and choose “Make default” on one of its models.`}
              </div>
            </div>
          )}
          {showRerankerHint && (
            <div className='bg-surface-subtle border-surface-sunken text-body text-ink-3 flex items-center gap-2.5 border-t px-[18px] py-3'>
              <Icon name='sort' size={18} className='text-ink-5 shrink-0' />
              <div className='flex-1'>
                No reranker yet. Adding one re-orders knowledge search results so the agent sees the most relevant passages
                first.
              </div>
            </div>
          )}
        </div>
      </section>

      {(tab === 'ALL' || tab === 'LANGUAGE_MODEL') && hasLanguageModels && (
        <UtilityModelCard orgId={orgId} projectId={projectId} />
      )}

      {catalogError && (
        <div className='text-body text-danger flex items-center gap-2.5'>
          <Icon name='error' size={18} />
          Couldn&apos;t load the provider catalog.
        </div>
      )}

      {visibleGroups.map((g) => {
        const entries = catalog.filter((c) => c.type === g.type && matches(c));
        if (entries.length === 0 && (q || catalog.length > 0)) return null;
        return (
          <section key={g.type} className='flex flex-col gap-2.5'>
            <div className='flex items-baseline gap-2.5'>
              <h2 className='text-title font-semibold'>{g.title}</h2>
              <span className='text-meta text-ink-4'>{g.tagline}</span>
            </div>
            <div className='grid grid-cols-1 gap-2.5 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4'>
              {entries.map((c) => (
                <CatalogCard key={`${c.type}-${c.provider}`} entry={c} base={base} />
              ))}
            </div>
          </section>
        );
      })}
      {(tab === 'ALL' || tab === 'LANGUAGE_MODEL') && (
        <Link href={`${base}/configs`} className='text-meta text-ink-4 hover:text-ink w-fit transition-colors'>
          All model configs, including ones not in a connection →
        </Link>
      )}
      {q && visibleGroups.every((g) => !catalog.some((c) => c.type === g.type && matches(c))) && (
        <div className='text-body text-ink-4'>No provider matches “{query}”.</div>
      )}
    </div>
  );
}

/* ---------------------------------------------------------------------------------------------
 * Connected table
 * ------------------------------------------------------------------------------------------- */

const GRID = 'grid grid-cols-[minmax(0,277.5fr)_minmax(0,213.5fr)_minmax(0,341.5fr)_minmax(0,213.5fr)_80px] items-center min-w-[640px]';
const TH = 'bg-surface-subtle text-ink-5 text-caption tracking-eyebrow self-stretch px-3 py-2.5 font-medium uppercase';
const TD = 'border-surface-sunken flex min-h-[58px] items-center self-stretch border-t px-3';

function ConnectedTable({ rows, base, loading }: { rows: ConnectionSummary[]; base: string; loading: boolean }) {
  return (
    <div className={GRID}>
      <div className={cn(TH, 'px-[18px]')}>Connection</div>
      <div className={TH}>Type</div>
      <div className={TH}>Environments</div>
      <div className={TH}>Last test</div>
      <div className={TH} />
      {loading && (
        <div className='text-body text-ink-4 border-surface-sunken col-span-5 border-t px-[18px] py-4'>Loading connections…</div>
      )}
      {!loading && rows.length === 0 && (
        <div className='text-body text-ink-4 border-surface-sunken col-span-5 border-t px-[18px] py-4'>
          Nothing connected yet. Pick a provider below — every connection is tested before it&apos;s saved.
        </div>
      )}
      {rows.map((c) => {
        const href = `${base}/connections/${c.id}`;
        const failed = c.lastTest?.status === 'FAILED';
        return (
          <React.Fragment key={c.id}>
            <Link href={href} className={cn(TD, 'text-ink gap-3 px-[18px] hover:[&_.conn-name]:underline')}>
              <ProviderTile provider={c.provider} size={32} />
              <span className='flex min-w-0 flex-col gap-0.5'>
                <span className='conn-name text-body truncate font-medium'>{c.name}</span>
                <span className='text-label text-ink-4 truncate'>{c.subtitle}</span>
              </span>
            </Link>
            <div className={cn(TD, 'text-body text-ink-2 gap-1.5')}>
              <Icon name={TYPE_ICONS[c.type]} size={17} className='text-ink-4 shrink-0' />
              {TYPE_LABELS[c.type]}
            </div>
            <div className={cn(TD, 'flex-wrap gap-1.5 py-2')}>
              {c.environments.map((e) => {
                const bad = e.credentialStatus !== 'OK' || !!e.problem;
                return (
                  <span
                    key={e.environmentId}
                    title={bad ? `${e.envName}: ${e.problem ?? e.credentialStatus.toLowerCase()}` : e.envName}
                    className={cn(
                      'text-label rounded-tag px-[7px] py-0.5 font-mono whitespace-nowrap',
                      bad ? 'bg-danger-soft text-danger-text' : 'bg-segmented-track text-ink',
                      !e.enabled && !bad && 'text-ink-5'
                    )}
                  >
                    {bad ? `${e.envName} · ${e.problem ?? (e.credentialStatus === 'MISSING' ? 'no key' : 'invalid key')}` : e.envName}
                  </span>
                );
              })}
            </div>
            <div className={cn(TD, 'text-body gap-1.5', failed ? 'text-danger' : 'text-success-text')}>
              {c.lastTest ? (
                <>
                  <span className={cn('size-[7px] shrink-0 rounded-full', failed ? 'bg-danger' : 'bg-success')} />
                  {failed
                    ? c.lastTest.failedEnvironment
                      ? `Failed on ${c.lastTest.failedEnvironment}`
                      : 'Failed'
                    : `Passed · ${timeAgo(c.lastTest.at)}`}
                </>
              ) : (
                <span className='text-ink-5'>Not tested</span>
              )}
            </div>
            <div className={TD}>
              <Link href={href} className='text-body text-primary hover:text-primary-hover font-medium'>
                {c.action === 'FIX' ? 'Fix' : 'Manage'}
              </Link>
            </div>
          </React.Fragment>
        );
      })}
    </div>
  );
}

/* ---------------------------------------------------------------------------------------------
 * Catalog card
 * ------------------------------------------------------------------------------------------- */

function CatalogCard({ entry, base }: { entry: CatalogEntry; base: string }) {
  const soon = entry.status === 'COMING_SOON';
  const connectHref = `${base}/connect/${TYPE_SLUGS[entry.type]}/${entry.provider.toLowerCase()}`;
  const href = entry.connectedConnectionId ? `${base}/connections/${entry.connectedConnectionId}` : connectHref;
  const inner = (
    <>
      <ProviderTile provider={entry.provider} size={32} />
      <span className='flex min-w-0 flex-1 flex-col gap-0.5'>
        <span className='text-body-lg truncate font-medium'>{entry.name}</span>
        <span className='text-ink-4 truncate text-xs'>{entry.tagline}</span>
      </span>
      {entry.connectedConnectionId && (
        <span className='bg-success-soft text-success-text text-caption shrink-0 rounded-tag px-[7px] py-0.5 whitespace-nowrap'>
          Connected
        </span>
      )}
      {soon && (
        <span className='bg-surface-sunken text-ink-4 text-caption shrink-0 rounded-tag px-[7px] py-0.5 whitespace-nowrap'>
          Coming soon
        </span>
      )}
    </>
  );
  const cls = 'bg-card border-border text-ink flex h-[60px] items-center gap-3 rounded-tile border px-3.5 py-3';
  if (soon)
    return (
      <div aria-disabled className={cn(cls, 'cursor-not-allowed opacity-60 grayscale')} title={`${entry.name} is coming soon`}>
        {inner}
      </div>
    );
  const interactive =
    'hover:border-primary hover:ring-focus-ring focus-visible:border-primary focus-visible:ring-focus-ring outline-none transition-[border-color,box-shadow] hover:ring-3 focus-visible:ring-3';
  const card = (
    <Link href={href} className={cn(cls, interactive)}>
      {inner}
    </Link>
  );
  if (!entry.connectedConnectionId) return card;
  // Already connected: the card opens that connection, so a second account / endpoint for the same
  // provider needs its own way in.
  return (
    <div className='flex flex-col gap-1'>
      {card}
      <Link
        href={connectHref}
        className='text-meta text-primary hover:text-primary-hover flex w-fit items-center gap-1 px-1 font-medium'
        aria-label={`Add another ${entry.name} connection`}
      >
        <Icon name='add' size={14} />
        Add another
      </Link>
    </div>
  );
}
