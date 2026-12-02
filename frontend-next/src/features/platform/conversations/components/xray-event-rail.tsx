'use client';

import { useEffect, useRef, useState } from 'react';
import Link from 'next/link';
import { useParams } from 'next/navigation';
import { useQuery } from '@tanstack/react-query';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import type { TimelineEvent } from '@/types/platform';
import type { RichEvent } from '../lib/turns';
import { agentsQueryOptions } from '@/features/platform/agents/api/queries';
import { modelConfigsQueryOptions } from '@/features/platform/model-configs/api/queries';
import { errorSummary } from '../lib/format';
import { providerLabel } from '../lib/run-errors';
import { tracesUrl } from '../lib/traces-url';
import { logLine, parseErrorBody, railTitle } from '../lib/xray-events';
import { JsonDark, eventHasError } from './conversation-ui';

/**
 * Right rail of the X-ray view: the chronological event log — every event the playback scrubber steps
 * through, synced both ways (scrubbing/playing highlights + auto-scrolls the matching row; clicking a
 * row scrubs the graph to it) — plus, when the current step carries an error, a danger callout with
 * the real recorded message and the raw response behind a disclosure (open by default). Offsets are
 * seconds since the first event.
 */
export function EventRail({
  events,
  activeIndex,
  onSelect
}: {
  events: TimelineEvent[];
  activeIndex: number;
  onSelect: (index: number) => void;
}) {
  const params = useParams<{
    orgId?: string;
    projectId?: string;
    envId?: string;
    conversationId?: string;
  }>();
  // Timeline traceIds are the platform's own trace-recorder UUIDs, not OTel trace ids, so only the
  // conversation (= OpenInference session.id) is passed.
  const traceHref = tracesUrl({ conversationId: params.conversationId });
  const { data: agents } = useQuery({
    ...agentsQueryOptions(params.envId ?? ''),
    enabled: !!params.envId
  });
  const { data: modelConfigs } = useQuery({
    ...modelConfigsQueryOptions(params.projectId ?? ''),
    enabled: !!params.projectId
  });
  const rowRefs = useRef<Map<number, HTMLButtonElement>>(new Map());
  const [rawOpen, setRawOpen] = useState(true);
  const t0 = events.length ? new Date(events[0].timestamp).getTime() : 0;

  useEffect(() => {
    rowRefs.current.get(activeIndex)?.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
  }, [activeIndex]);

  const current = events[activeIndex] as RichEvent | undefined;
  const currentError =
    current && (current.type === 'tool_call' || current.type === 'agent_invocation_end')
      ? current.error
      : null;
  const body = currentError ? parseErrorBody(currentError) : null;
  const keyProblem = Boolean(body && (body.status === 401 || body.code === 'invalid_api_key'));
  const failedAgentId = current && 'agentId' in current ? (current.agentId as string | null) : null;
  const failedAgent = agents?.find((a) => a.id === failedAgentId);
  const failedModel = modelConfigs?.find((m) => m.id === failedAgent?.modelConfigId);
  const modelsHref =
    params.orgId && params.projectId
      ? `/orgs/${params.orgId}/projects/${params.projectId}/models`
      : null;

  return (
    <aside className='bg-surface-subtle border-border flex shrink-0 flex-col overflow-y-auto max-lg:border-t lg:w-[380px] lg:border-l'>
      <div className='text-ink-5 px-5 pt-[18px] pb-2.5 text-caption font-medium tracking-eyebrow uppercase'>
        Events
      </div>
      <div className='flex max-h-[360px] flex-col gap-0.5 overflow-y-auto px-3 text-body'>
        {events.length === 0 ? (
          <div className='text-ink-4 p-2'>Nothing recorded in this conversation yet.</div>
        ) : (
          events.map((event, i) => {
            const active = i === activeIndex;
            const failed = eventHasError(event);
            return (
              <button
                key={i}
                ref={(el) => {
                  if (el) rowRefs.current.set(i, el);
                  else rowRefs.current.delete(i);
                }}
                type='button'
                onClick={() => onSelect(i)}
                aria-pressed={active}
                title={logLine(event)}
                className={cn(
                  'flex w-full items-center gap-2.5 rounded-input border p-2 text-left transition-colors',
                  active ? 'bg-card border-border' : 'hover:bg-hover-wash border-transparent'
                )}
              >
                <span className='text-ink-5 w-14 shrink-0 font-mono text-caption'>
                  {((new Date(event.timestamp).getTime() - t0) / 1000).toFixed(3)}
                </span>
                <span className={cn('truncate', failed ? 'text-danger font-medium' : 'text-ink')}>
                  {railTitle(event)}
                </span>
              </button>
            );
          })
        )}
      </div>

      {current && currentError && body && (
        <>
          <div className='bg-card border-danger-border mx-5 mt-4 flex flex-col gap-2.5 rounded-tile border p-4'>
            <div className='text-danger-text flex items-center gap-2 text-sm font-medium'>
              {keyProblem ? <Icons.lock size={19} /> : <Icons.alertCircle size={19} />}
              {keyProblem
                ? `${providerLabel(failedModel?.provider)} rejected the API key`
                : railTitle(current)}
            </div>
            <p className='text-ink-2 m-0 text-body leading-relaxed break-words'>
              {keyProblem && failedModel
                ? `The key linked to ${failedModel.modelName} is invalid, so ${failedAgent?.name ?? 'the agent'} couldn't generate a reply.`
                : errorSummary(currentError)}
            </p>
            {keyProblem && modelsHref && (
              <div className='flex gap-2'>
                <Link
                  href={modelsHref}
                  className='bg-primary hover:bg-primary-hover text-primary-foreground hover:text-primary-foreground flex h-8 items-center rounded-button px-3 text-meta font-medium'
                >
                  Update key
                </Link>
                {traceHref && (
                  <a
                    href={traceHref}
                    target='_blank'
                    rel='noreferrer'
                    className='border-border-strong text-ink hover:bg-surface-subtle flex h-8 items-center rounded-button border px-3 text-meta font-medium'
                  >
                    Open trace
                  </a>
                )}
              </div>
            )}
          </div>
          <div className='mx-5 my-3 flex flex-col gap-1.5'>
            <button
              type='button'
              onClick={() => setRawOpen((o) => !o)}
              className='text-ink-3 flex items-center gap-1 text-xs'
            >
              {rawOpen ? <Icons.chevronDown size={16} /> : <Icons.chevronRight size={16} />}
              Raw response
            </button>
            {rawOpen && (
              <JsonDark value={body.raw} maxHeight={280} className='text-caption leading-relaxed' />
            )}
          </div>
        </>
      )}
      {current && !currentError && (
        <div className='mx-5 my-3 flex flex-col gap-1.5'>
          <button
            type='button'
            onClick={() => setRawOpen((o) => !o)}
            className='text-ink-3 flex items-center gap-1 text-xs'
          >
            {rawOpen ? <Icons.chevronDown size={16} /> : <Icons.chevronRight size={16} />}
            Raw event
          </button>
          {rawOpen && (
            <JsonDark value={current} maxHeight={280} className='text-caption leading-relaxed' />
          )}
        </div>
      )}
    </aside>
  );
}
