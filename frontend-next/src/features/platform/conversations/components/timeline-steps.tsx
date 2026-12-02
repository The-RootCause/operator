'use client';

// Step rows of a transcript turn (tool calls, KB retrievals, state writes, reply checks, routing /
// hop-cap markers, delegations) for `timeline-view.tsx`.

import { useState, type ReactNode } from 'react';
import { Icons } from '@/components/icons';
import { Eyebrow, Pill } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import type {
  ActivityNode,
  DelegationActivityNode,
  HopCapActivityNode,
  RoutingActivityNode
} from '../lib/timeline-nesting';
import {
  agentLabel,
  handlingAgent,
  hopCapTitle,
  routingFlags,
  routingTitle,
  type RoutingEvent
} from '../lib/routing';
import { errorSummary, formatMs, formatShortOffset, inlineValue, ts } from '../lib/format';
import { KeyValueLines, ReplyCheckDetail } from './conversation-ui';
import { replyCheckSummary, replyCheckTextClass } from '../lib/reply-check';
import { stepCountLabel } from '../lib/step-placement';
import { AgentBubble } from './timeline-bubbles';

/* ------------------------------------------------------------------------------------------------
 * Step rows
 * --------------------------------------------------------------------------------------------- */

function StepRow({
  icon,
  children,
  meta,
  className
}: {
  icon: ReactNode;
  children: ReactNode;
  meta?: ReactNode;
  className?: string;
}) {
  return (
    <div className={cn('flex items-start gap-2.5 text-body', className)}>
      <span className='mt-px flex shrink-0'>{icon}</span>
      <div className='min-w-0 flex-1'>{children}</div>
      {meta && <span className='text-ink-5 shrink-0 font-mono text-label'>{meta}</span>}
    </div>
  );
}

/** "· Billing" after a step, naming the agent that ran it (agent routing / delegated children). */
function StepAgent({ name }: { name: string | null }) {
  if (!name) return null;
  return <span className='text-ink-4 shrink-0 truncate text-xs font-normal'>· {name}</span>;
}

function ToolCallCard({
  node,
  offset,
  rootName
}: {
  node: Extract<ActivityNode, { kind: 'tool_call' }>;
  offset: string;
  rootName: string;
}) {
  const e = node.event;
  const [open, setOpen] = useState(true);
  const failed = Boolean(e.error);
  return (
    <div className='border-border-strong overflow-hidden rounded-tile border'>
      <button
        type='button'
        onClick={() => setOpen((o) => !o)}
        className='bg-surface-subtle flex w-full items-center gap-2.5 px-3 py-2 text-left text-body'
        aria-expanded={open}
      >
        {failed ? (
          <Icons.circleX size={17} className='text-danger shrink-0' />
        ) : (
          <Icons.circleCheck size={17} className='text-success shrink-0' />
        )}
        <span className='text-ink truncate font-mono font-semibold'>{e.toolName ?? 'tool'}</span>
        <StepAgent name={handlingAgent(e, rootName)} />
        <Pill tone={failed ? 'danger' : 'success'} mono className='h-[18px] rounded px-1.5'>
          {failed ? 'error' : 'ok'}
        </Pill>
        <span className='flex-1' />
        <span className='text-ink-5 font-mono text-label' title={`Started ${offset} into the turn`}>
          {formatMs(e.latencyMs)}
        </span>
        {open ? (
          <Icons.chevronUp size={16} className='text-ink-4' />
        ) : (
          <Icons.chevronDown size={16} className='text-ink-4' />
        )}
      </button>
      {open && (
        <div className='border-surface-sunken grid grid-cols-2 border-t'>
          <div className='border-surface-sunken flex min-w-0 flex-col gap-1.5 border-r px-3 py-2.5'>
            <Eyebrow>Input</Eyebrow>
            <div className='max-h-56 overflow-auto'>
              <KeyValueLines value={e.arguments} />
            </div>
          </div>
          <div className='flex min-w-0 flex-col gap-1.5 px-3 py-2.5'>
            <Eyebrow>{failed ? 'Error' : 'Output'}</Eyebrow>
            <div className='max-h-56 overflow-auto'>
              {failed ? (
                <pre className='text-danger-text m-0 font-mono text-xs whitespace-pre-wrap'>
                  {errorSummary(e.error ?? '')}
                </pre>
              ) : (
                <KeyValueLines value={e.result} keyClassName='text-ink-3' />
              )}
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

function formatScore(value: number): string {
  return value.toFixed(3);
}

function KbRow({
  node,
  offset,
  rootName
}: {
  node: Extract<ActivityNode, { kind: 'kb_retrieval' }>;
  offset: string;
  rootName: string;
}) {
  const e = node.event;
  const [open, setOpen] = useState(false);
  const sources = Array.isArray(e.sources) ? e.sources : [];
  return (
    <StepRow icon={<Icons.book size={17} className='text-success' />} meta={offset}>
      <button
        type='button'
        className='flex items-center gap-1 text-left'
        onClick={() => sources.length > 0 && setOpen((o) => !o)}
      >
        Retrieved <b className='font-semibold'>{e.sourceCount}</b> knowledge source
        {e.sourceCount === 1 ? '' : 's'} <StepAgent name={handlingAgent(e, rootName)} />
        {e.weakHit && (
          <span
            className='ml-1'
            title='Best match relevance below 0.5 — the answer may not be grounded in the knowledge base'
          >
            <Pill tone='warning' className='h-[18px] rounded px-1.5'>
              weak match
            </Pill>
          </span>
        )}
        {sources.length > 0 &&
          (open ? (
            <Icons.chevronDown size={13} className='text-ink-4' />
          ) : (
            <Icons.chevronRight size={13} className='text-ink-4' />
          ))}
      </button>
      {open && (
        <div className='border-border bg-surface-subtle mt-2 flex flex-col gap-1.5 rounded-tile border p-2.5'>
          {sources.map((s, i) => (
            <div key={i} className='flex flex-col gap-0.5'>
              {(s.score != null || s.rerankScore != null || s.relevance != null) && (
                <span className='text-ink-5 font-mono text-label'>
                  {[
                    s.relevance != null ? `relevance ${formatScore(s.relevance)}` : null,
                    s.score != null ? `score ${formatScore(s.score)}` : null,
                    s.rerankScore != null ? `rerank ${formatScore(s.rerankScore)}` : null,
                    s.retrievalSource ? s.retrievalSource : null
                  ]
                    .filter(Boolean)
                    .join(' · ')}
                </span>
              )}
              <p className='text-ink-2 m-0 text-meta leading-snug'>{s.text}</p>
            </div>
          ))}
        </div>
      )}
    </StepRow>
  );
}

function StateRow({
  node,
  offset
}: {
  node: Extract<ActivityNode, { kind: 'state_update' }>;
  offset: string;
}) {
  const e = node.event;
  return (
    <StepRow icon={<Icons.database size={17} className='text-primary' />} meta={offset}>
      State updated{' '}
      <span className='bg-primary-soft text-primary-text rounded px-1.5 py-px font-mono text-xs'>
        {e.variableName} = {inlineValue(e.afterValue, 48)}
      </span>
    </StepRow>
  );
}

/** A reply check on the turn's final reply ("Reply check · corrected · 1 re-prompt"); violations on expand. */
function ReplyCheckRow({
  node,
  offset,
  rootName
}: {
  node: Extract<ActivityNode, { kind: 'reply_check' }>;
  offset: string;
  rootName: string;
}) {
  const e = node.event;
  const [open, setOpen] = useState(false);
  return (
    <StepRow icon={<Icons.rule size={17} className={replyCheckTextClass(e)} />} meta={offset}>
      <button
        type='button'
        className='flex flex-wrap items-center gap-1 text-left'
        onClick={() => setOpen((o) => !o)}
        aria-expanded={open}
      >
        <span className='text-ink'>{replyCheckSummary(e)}</span>
        <StepAgent name={handlingAgent(e, rootName)} />
        {open ? (
          <Icons.chevronDown size={13} className='text-ink-4' />
        ) : (
          <Icons.chevronRight size={13} className='text-ink-4' />
        )}
      </button>
      {open && (
        <div className='border-border bg-surface-subtle mt-2 rounded-tile border p-2.5'>
          <ReplyCheckDetail event={e} />
        </div>
      )}
    </StepRow>
  );
}

/** A transfer / return marker between a turn's hops. */
export function RoutingRow({ event, offset }: { event: RoutingEvent; offset?: string }) {
  const flags = routingFlags(event);
  return (
    <StepRow
      icon={
        event.type === 'agent_transfer' ? (
          <Icons.east size={17} className={event.capped ? 'text-warning' : 'text-brand'} />
        ) : (
          <Icons.replay size={17} className='text-brand' />
        )
      }
      meta={offset}
    >
      <span className='text-ink'>{routingTitle(event)}</span>
      {event.reason && <span className='text-ink-3'> — {event.reason}</span>}
      {flags.map((f) => (
        <Pill
          key={f}
          tone={f === 'hop cap' ? 'warning' : 'neutral'}
          className='ml-1.5 h-[18px] rounded px-1.5'
        >
          {f}
        </Pill>
      ))}
      {event.fromAgentName && (
        <div className='text-ink-4 text-xs'>
          from {agentLabel({ name: event.fromAgentName, slug: event.fromAgentSlug })}
        </div>
      )}
    </StepRow>
  );
}

/** The turn hit its hop cap — a neutral marker ("Hop limit reached (4/4)" + "fallback reply"). */
export function HopCapRow({
  event,
  offset
}: {
  event: HopCapActivityNode['event'];
  offset?: string;
}) {
  return (
    <StepRow icon={<Icons.info size={17} className='text-ink-4' />} meta={offset}>
      <span className='text-ink-2'>{hopCapTitle(event)}</span>
      {event.fallback && (
        <Pill tone='neutral' className='ml-1.5 h-[18px] rounded px-1.5'>
          fallback reply
        </Pill>
      )}
      {(event.agentName || event.agentSlug) && (
        <div className='text-ink-4 text-xs'>
          last hop: {agentLabel({ name: event.agentName, slug: event.agentSlug })}
        </div>
      )}
    </StepRow>
  );
}

function extractTaskText(input: unknown): string | null {
  if (input && typeof input === 'object' && 'task' in input) {
    const task = (input as Record<string, unknown>).task;
    return typeof task === 'string' && task.length > 0 ? task : null;
  }
  return null;
}

function DelegationBlock({
  node,
  turnStart,
  depth
}: {
  node: DelegationActivityNode;
  turnStart: number;
  depth: number;
}) {
  const [showReply, setShowReply] = useState(false);
  const name = node.start.agentName ?? node.start.agentSlug ?? 'subagent';
  const task = extractTaskText(node.start.input);
  const reply = node.end && typeof node.end.output === 'string' ? node.end.output : null;
  return (
    <div className='flex flex-col'>
      <div className='bg-primary-softer border-surface-sunken flex items-start gap-2.5 border-b px-3.5 py-2.5 text-body'>
        <Icons.split size={17} className='text-primary mt-px shrink-0' />
        <div className='min-w-0 flex-1'>
          Handed off to <b className='font-semibold'>{name}</b>
          {task && <span className='text-ink-3'> — “{task}”</span>}
        </div>
        <span className='text-ink-5 shrink-0 font-mono text-label'>
          {formatShortOffset(ts(node.start.timestamp) - turnStart)}
        </span>
      </div>
      <div className='border-surface-sunken flex flex-col gap-2 border-b py-2.5 pr-3.5 pl-[38px]'>
        {node.children.length === 0 && !node.end && (
          <span className='text-ink-4 text-meta'>Waiting for {name}…</span>
        )}
        {node.children.map((child, i) => (
          <StepNode key={i} node={child} turnStart={turnStart} depth={depth + 1} rootName={name} />
        ))}
        {node.end?.error ? (
          <StepRow
            icon={<Icons.alertCircle size={17} className='text-danger' />}
            meta={formatMs(node.end.latencyMs)}
          >
            <span className='text-danger-text'>
              <b className='font-semibold'>{name}</b> failed: {errorSummary(node.end.error)}
            </span>
          </StepRow>
        ) : node.end ? (
          <StepRow
            icon={<Icons.agents size={17} className='text-primary' />}
            meta={formatMs(node.end.latencyMs)}
          >
            <div className='flex flex-col gap-1.5'>
              <button
                type='button'
                onClick={() => setShowReply((o) => !o)}
                className='text-ink-4 flex items-center gap-1 text-left text-xs'
              >
                {name} replied{reply || node.end.output != null ? '' : ' (no output)'}
                {(reply || node.end.output != null) &&
                  (showReply ? <Icons.chevronDown size={12} /> : <Icons.chevronRight size={12} />)}
              </button>
              {showReply &&
                (reply ? (
                  <AgentBubble>{reply}</AgentBubble>
                ) : (
                  <KeyValueLines value={node.end.output} keyClassName='text-ink-3' />
                ))}
            </div>
          </StepRow>
        ) : null}
      </div>
    </div>
  );
}

function nodeTimestamp(node: ActivityNode): string {
  return node.kind === 'delegation' ? node.start.timestamp : node.event.timestamp;
}

export function StepNode({
  node,
  turnStart,
  depth,
  rootName
}: {
  node: ActivityNode;
  turnStart: number;
  depth: number;
  rootName: string;
}) {
  const offset = formatShortOffset(ts(nodeTimestamp(node)) - turnStart);
  switch (node.kind) {
    case 'tool_call':
      return <ToolCallCard node={node} offset={offset} rootName={rootName} />;
    case 'kb_retrieval':
      return <KbRow node={node} offset={offset} rootName={rootName} />;
    case 'routing':
      return <RoutingRow event={node.event} offset={offset} />;
    case 'hop_cap':
      return <HopCapRow event={node.event} offset={offset} />;
    case 'state_update':
      return <StateRow node={node} offset={offset} />;
    case 'reply_check':
      return <ReplyCheckRow node={node} offset={offset} rootName={rootName} />;
    case 'delegation':
      return depth === 0 ? (
        <DelegationBlock node={node} turnStart={turnStart} depth={depth} />
      ) : (
        <div className='border-border overflow-hidden rounded-tile border'>
          <DelegationBlock node={node} turnStart={turnStart} depth={depth} />
        </div>
      );
  }
}

type CollapsedRun =
  | { kind: 'routing'; node: RoutingActivityNode | HopCapActivityNode }
  | { kind: 'steps'; nodes: ActivityNode[] };

/** Splits a run of steps at its routing markers (which stay visible when steps are collapsed). */
export function splitAtRouting(nodes: ActivityNode[]): CollapsedRun[] {
  const out: CollapsedRun[] = [];
  for (const node of nodes) {
    if (node.kind === 'routing' || node.kind === 'hop_cap') {
      out.push({ kind: 'routing', node });
      continue;
    }
    const last = out.at(-1);
    if (last?.kind === 'steps') last.nodes.push(node);
    else out.push({ kind: 'steps', nodes: [node] });
  }
  return out;
}

/** A collapsed run of steps ("Show steps" off): one row in its place, expandable on its own. */
export function CollapsedSteps({ count, children }: { count: number; children: ReactNode }) {
  const [open, setOpen] = useState(false);
  return (
    <div className='flex flex-col gap-2 pl-[42px]'>
      <button
        type='button'
        onClick={() => setOpen((o) => !o)}
        aria-expanded={open}
        className='text-ink-4 hover:text-ink flex items-center gap-1 self-start text-xs'
      >
        {open ? <Icons.chevronDown size={12} /> : <Icons.chevronRight size={12} />}
        {stepCountLabel(count)}
      </button>
      {open && (
        <div className='bg-card border-border flex flex-col overflow-hidden rounded-card border'>
          {children}
        </div>
      )}
    </div>
  );
}
