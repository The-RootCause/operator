'use client';

import { usePlatformSession } from '@/lib/platform-api/session-context';
import type { PlatformSession } from '@/lib/platform-api/session';
import { useMemo, useState, type ReactNode } from 'react';
import dynamic from 'next/dynamic';
import { useQuery, useSuspenseQuery } from '@tanstack/react-query';
import { Select, Skeleton, Switch } from 'antd';
import { parseAsStringEnum, useQueryState } from 'nuqs';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import type { AgentGraph, TimelineEvent } from '@/types/platform';
import {
  activeAgentQueryOptions,
  agentGraphQueryOptions,
  conversationStateQueryOptions,
  conversationTimelineQueryOptions
} from '../api/queries';
import { stateFromEvents } from '../lib/routing';
import { ActiveAgentChip } from './active-agent-chip';
import { formatDateTime, formatMs, truncate } from '../lib/format';
import { deriveConversationStatus, groupTurns, type RichEvent } from '../lib/turns';
import { StatusPill } from './conversation-ui';
import { TimelineView } from './timeline-view';
import { SystemVariablesButton } from './system-variables-card';
import { TraceView } from './trace-view';
import { DebugEventsView } from './debug-events-view';
import { tracesUrl } from '../lib/traces-url';
import { SHOW_STEPS_KEY, TRANSLATE_KEY, useBooleanPreference } from '../lib/transcript-preferences';
import { TranscriptTranslationProvider } from './translated-text';
import { useParams } from 'next/navigation';
import {
  ConversationFunctionsPanel,
  EndConversationButton,
  isConversationEnded
} from '@/features/platform/functions/components/conversation-functions';

// `XRayGraph` pulls in `@xyflow/react` (and transitively `dagre`), which blows up Turbopack's SSR
// module-chunk loader: merely *importing* that module statically makes Next's RSC->SSR
// `getComponentNameFromType`/`readChunk` machinery recurse until `Maximum call stack size exceeded`
// on every load of this route (confirmed by bisection; `next dev --webpack` hits the same thing).
// So it's a genuinely client-only `next/dynamic` import (`ssr: false`), keeping `@xyflow/react`/
// `dagre` out of the server render's module graph entirely.
const XRayGraph = dynamic(() => import('./xray-graph').then((m) => m.XRayGraph), {
  ssr: false,
  loading: () => (
    <div className='p-8'>
      <Skeleton active paragraph={{ rows: 6 }} />
    </div>
  )
});


const TABS = ['transcript', 'trace', 'xray', 'events', 'functions'] as const;
type Tab = (typeof TABS)[number];

/**
 * One conversation's debug view (2026-11 redesign). Full-bleed layout — no
 * `PageContainer`: a white header band (first user message as the title, status pill, principal /
 * started / turns / total time / event count meta row, and `SubNav` tabs Transcript | Trace | X-Ray
 * | Events, tab persisted in the URL as `?tab=`), then the active tab filling the rest of the
 * viewport with its own scroll regions and right rail. All four tabs render the same `events` array
 * fetched once here; turn grouping is computed once (`groupTurns`) and shared.
 *
 * Pure playback/inspection of a conversation that already happened — no composer; live chat is the
 * agent editor's Chat modal (`features/chat/components/ChatWindow.tsx`).
 *
 * Conversations are environment-scoped, so this only carries `envId`/`conversationId`; the X-Ray
 * graph query needs the timeline's `agentId`, hence a plain dependent `useQuery` for it.
 */
export function ConversationDetailView({ envId, conversationId }: { envId: string; conversationId: string }) {
  const { data: timeline } = useSuspenseQuery(conversationTimelineQueryOptions(conversationId));
  const tracesHref = tracesUrl({ conversationId });
  const [tab, setTab] = useQueryState('tab', parseAsStringEnum([...TABS]).withDefault('transcript'));
  // "Show steps" and "Translate" are remembered per browser (localStorage, try/catch guarded).
  const [showSteps, setShowSteps] = useBooleanPreference(SHOW_STEPS_KEY, true);
  const [translate, setTranslate] = useBooleanPreference(TRANSLATE_KEY, false);
  const session = usePlatformSession();
  const [turnFilter, setTurnFilter] = useState<number | 'all'>(0);
  const routeParams = useParams<{ orgId: string; projectId: string }>();
  const functionsHref = `/orgs/${routeParams.orgId}/projects/${routeParams.projectId}/env/${envId}/functions`;
  const modelsHref = `/orgs/${routeParams.orgId}/projects/${routeParams.projectId}/models`;
  // After "End conversation", the Functions tab polls a while for the lifecycle runs it fired.
  const [watchUntil, setWatchUntil] = useState(0);
  const ended = isConversationEnded(timeline.status);

  const events: RichEvent[] = timeline.events;
  const { preamble, turns } = useMemo(() => groupTurns(events), [events]);
  const agentName = timeline.agentName ?? timeline.agentSlug ?? 'Agent';
  const status = deriveConversationStatus(turns, timeline.currentState);
  const firstUser = turns.find((t) => t.userMessage)?.userMessage?.content;
  const title = firstUser ? truncate(firstUser.replace(/\s+/g, ' ').trim(), 80) : `${agentName} conversation`;
  const totalMs = turns.reduce((acc, t) => acc + (t.rootEnd?.latencyMs ?? 0), 0);
  const safeTurn = turnFilter === 'all' ? 'all' : Math.min(turnFilter, Math.max(turns.length - 1, 0));

  const tabIcon: Record<Tab, ReactNode> = {
    transcript: <Icons.chat size={17} />,
    trace: <Icons.timeline size={17} />,
    xray: <Icons.xray size={17} />,
    events: <Icons.list size={17} />,
    functions: <Icons.functions size={17} />
  };
  const tabLabel: Record<Tab, string> = {
    transcript: 'Transcript',
    trace: 'Trace',
    xray: 'X-Ray',
    events: 'Events',
    functions: 'Functions'
  };

  const turnOptions = [
    ...turns.map((t) => ({ label: `Turn ${t.index + 1}`, value: String(t.index) })),
    { label: 'All', value: 'all' }
  ];

  const turnIndex = safeTurn === 'all' ? 'all' : String(safeTurn);

  // Right rail (Transcript): details, derived values and final state. The live state endpoint wins;
  // the timeline's own state writes are the fallback while it loads or if it fails.
  const { data: activeAgent } = useQuery({ ...activeAgentQueryOptions(conversationId), retry: false });
  const { data: liveState } = useQuery({ ...conversationStateQueryOptions(conversationId), retry: false });
  const details = {
    conversationId,
    status: timeline.status,
    currentState: timeline.currentState ?? null,
    createdAt: timeline.createdAt,
    principal: principalLabel(timeline.principalId, session),
    rootAgent: { name: agentName, slug: timeline.agentSlug },
    activeAgent,
    finalState: liveState ?? stateFromEvents(events),
    events,
    metadata: timeline.metadata
  };

  return (
    <div className='flex min-h-0 flex-1 flex-col'>
      <header className='bg-card border-border flex shrink-0 flex-col gap-3.5 border-b px-4 pt-5 md:px-8'>
        <div className='flex flex-wrap items-center gap-3'>
          <div className='flex min-w-0 flex-1 flex-col gap-1.5'>
            <div className='flex min-w-0 items-center gap-2.5'>
              <h1 className='text-ink m-0 truncate text-stat font-semibold tracking-tight' title={firstUser ?? undefined}>
                {title}
              </h1>
              <StatusPill {...status} />
              {tab === 'trace' && turns.length > 0 && (
                <>
                  <span className='flex-1' />
                  {turns.length <= 5 ? (
                    <div className='bg-sidebar flex shrink-0 gap-0.5 rounded-input p-[3px] text-meta' role='tablist'>
                      {turnOptions.map((o) => (
                        <button
                          key={o.value}
                          type='button'
                          role='tab'
                          aria-selected={turnIndex === o.value}
                          onClick={() => setTurnFilter(o.value === 'all' ? 'all' : Number(o.value))}
                          className={cn(
                            'rounded-nav px-2.5 py-1 whitespace-nowrap',
                            turnIndex === o.value ? 'bg-card text-ink font-medium' : 'text-ink-3 hover:text-ink'
                          )}
                        >
                          {o.label}
                        </button>
                      ))}
                    </div>
                  ) : (
                    <Select
                      size='small'
                      value={turnIndex}
                      onChange={(v: string) => setTurnFilter(v === 'all' ? 'all' : Number(v))}
                      options={turnOptions}
                      style={{ width: 120 }}
                    />
                  )}
                </>
              )}
            </div>
            {tab !== 'trace' && (
              <div className='text-ink-3 flex flex-wrap gap-x-4 gap-y-1 text-meta'>
                <span className='flex h-[18px] min-w-0 items-center gap-1' title={`Principal: ${timeline.principalId}`}>
                  <Icons.user size={15} />
                  <span className='max-w-[220px] truncate'>{principalLabel(timeline.principalId, session)}</span>
                </span>
                <span className='flex h-[18px] items-center gap-1'>
                  <Icons.clock size={15} />
                  {formatDateTime(timeline.createdAt)}
                </span>
                <span className='flex h-[18px] items-center gap-1'>
                  <Icons.refresh size={15} />
                  {turns.length} turn{turns.length === 1 ? '' : 's'}
                </span>
                <ActiveAgentChip conversationId={conversationId} />
                {totalMs > 0 && (
                  <span className='flex h-[18px] items-center gap-1' title='Sum of recorded turn latencies'>
                    <Icons.activity size={15} />
                    {formatMs(totalMs).replace(' ', '')} total
                  </span>
                )}
              </div>
            )}
          </div>
          <SystemVariablesButton conversationId={conversationId} />
          {!ended && (
            <EndConversationButton
              conversationId={conversationId}
              onEnded={() => {
                setWatchUntil(Date.now() + 20_000);
                void setTab('functions');
              }}
            />
          )}
          {tracesHref && (
            <a
              href={tracesHref}
              target='_blank'
              rel='noreferrer'
              className='border-border-strong text-ink hover:bg-surface-subtle flex h-8 shrink-0 items-center gap-1.5 rounded-button border px-3 text-meta font-medium whitespace-nowrap'
            >
              <Icons.externalLink size={16} />
              Open traces
            </a>
          )}
        </div>
        <nav className='text-ink-3 flex items-center gap-6 text-body max-lg:overflow-x-auto max-lg:[scrollbar-width:none]'>
          {TABS.map((t) => (
            <button
              key={t}
              type='button'
              onClick={() => void setTab(t)}
              aria-current={tab === t ? 'page' : undefined}
              className={cn(
                '-mb-px flex shrink-0 items-center gap-1.5 border-b-2 pb-3 whitespace-nowrap transition-colors',
                tab === t ? 'border-primary text-ink font-medium' : 'hover:text-ink border-transparent'
              )}
            >
              <span className={cn('flex h-5 items-center', tab === t && 'text-primary')}>{tabIcon[t]}</span>
              {tabLabel[t]}
              {t === 'events' && <span className='bg-sidebar rounded-full px-1.5 text-caption font-normal'>{events.length}</span>}
            </button>
          ))}
          {tab === 'transcript' && (
            <>
              <span className='flex-1' />
              <div className='text-ink-3 flex shrink-0 items-center gap-2 pb-3 text-meta whitespace-nowrap'>
                <Switch id='conversation-translate' size='small' checked={translate} onChange={setTranslate} />
                <label
                  htmlFor='conversation-translate'
                  className='cursor-pointer'
                  title='Show messages in English (translated on demand with the project’s utility model, cached)'
                >
                  Translate
                </label>
              </div>
              <div className='text-ink-3 flex shrink-0 items-center gap-2 pb-3 text-meta whitespace-nowrap'>
                <Switch id='conversation-show-steps' size='small' checked={showSteps} onChange={setShowSteps} />
                <label htmlFor='conversation-show-steps' className='cursor-pointer'>
                  Show steps
                </label>
              </div>
            </>
          )}
        </nav>
      </header>

      {tab === 'transcript' ? (
        <TranscriptTranslationProvider
          conversationId={conversationId}
          projectId={routeParams.projectId}
          modelsHref={modelsHref}
          enabled={translate}
        >
          <TimelineView
            turns={turns}
            preamble={preamble}
            agentName={agentName}
            showSteps={showSteps}
            details={details}
          />
        </TranscriptTranslationProvider>
      ) : tab === 'trace' ? (
        <TraceView events={events} turns={turns} turnFilter={safeTurn} />
      ) : tab === 'functions' ? (
        <ConversationFunctionsPanel
          envId={envId}
          conversationId={conversationId}
          functionsHref={functionsHref}
          watchUntil={watchUntil}
        />
      ) : tab === 'xray' ? (
        <XRayGraphSection envId={envId} agentId={timeline.agentId} events={timeline.events} />
      ) : (
        <DebugEventsView events={events} />
      )}
    </div>
  );
}

function XRayGraphSection({ envId, agentId, events }: { envId: string; agentId: string; events: TimelineEvent[] }) {
  const { data: graph, isLoading } = useQuery(agentGraphQueryOptions(envId, agentId));
  if (isLoading || !graph) {
    return (
      <div className='p-8'>
        <Skeleton active paragraph={{ rows: 6 }} />
      </div>
    );
  }
  return <XRayGraph graph={graph as AgentGraph} events={events} />;
}

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Who the conversation is with, readable (the header showed a raw UUID). The signed-in user
 * is "You (name)"; another platform user id (a UUID) is shortened to "User 5ae102b3" (the full id
 * stays in the tooltip); an external runtime user id (Voiceflow-style `userId`) is shown as is.
 */
function principalLabel(principalId: string | null | undefined, session: PlatformSession | null): string {
  if (!principalId) return 'Unknown user';
  if (session?.user?.id && principalId === session.user.id) {
    const name = session.user.name?.trim() || session.user.email;
    return name ? `You (${name})` : 'You';
  }
  return UUID_RE.test(principalId) ? `User ${principalId.slice(0, 8)}` : principalId;
}
