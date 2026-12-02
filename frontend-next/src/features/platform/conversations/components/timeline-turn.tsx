'use client';

// One transcript turn (+ the preamble's opening messages / initial state) for `timeline-view.tsx`.

import { useState } from 'react';
import { Icons } from '@/components/icons';
import type { MessageTimelineEvent } from '@/types/platform';
import { handlingAgent } from '../lib/routing';
import { errorSummary, formatMs, formatShortOffset, inlineValue, ts } from '../lib/format';
import { turnActivity, type IndexedEvent, type Turn } from '../lib/turns';
import { TurnRule } from './conversation-ui';
import { placeSteps } from '../lib/step-placement';
import type { HandoffTimelineEvent } from '../lib/turns';
import {
  HandoffMarker,
  HandoffNotice,
  HumanAgentMessage,
  isHandoffNotice,
  isHumanAgentMessage
} from './handoff-ui';
import {
  AgentAvatar,
  AgentBubble,
  FunctionSourcePill,
  ReplyText,
  UserBubble
} from './timeline-bubbles';
import { CollapsedSteps, HopCapRow, RoutingRow, StepNode, splitAtRouting } from './timeline-steps';

type HandoffItem =
  | { kind: 'marker'; event: HandoffTimelineEvent }
  | { kind: 'message'; event: MessageTimelineEvent };

/* ------------------------------------------------------------------------------------------------
 * One turn
 * --------------------------------------------------------------------------------------------- */

export function TurnView({
  turn,
  agentName,
  showSteps,
  active,
  onSelect
}: {
  turn: Turn;
  agentName: string;
  showSteps: boolean;
  active: boolean;
  onSelect: () => void;
}) {
  const activity = turnActivity(turn);
  const hasSteps = activity.length > 0;
  // Human handoff: human-agent messages, service notices and handoff markers render after the AI's
  // own reply, in time order (see handoff-ui.tsx); only AI replies go into the steps card.
  const aiReplies = turn.replies.filter((r) => !isHumanAgentMessage(r) && !isHandoffNotice(r));
  const handoffItems = turn.events
    .flatMap(({ event }): HandoffItem[] => {
      if (event.type === 'handoff')
        return event.kind === 'relayed' ? [] : [{ kind: 'marker', event }];
      if (event.type === 'message' && (isHumanAgentMessage(event) || isHandoffNotice(event))) {
        return [{ kind: 'message', event }];
      }
      return [];
    })
    .toSorted((a, b) => ts(a.event.timestamp) - ts(b.event.timestamp));
  const lastReply = aiReplies.at(-1) ?? turn.replies.at(-1);
  const inProgress = Boolean(turn.rootStart && !turn.rootEnd);
  // Steps and replies in timestamp order (`placeSteps`; ties keep steps first, so a hop's steps
  // precede its reply): after a transfer, the preface stays above the marker and the receiving
  // agent's reply below it. Consecutive steps form one group.
  const segments = placeSteps(activity, aiReplies);

  // Top-level nodes render as card rows; non-delegation rows get the card's row padding.
  const stepRows = (nodes: typeof activity, keyPrefix: string) =>
    nodes.map((node, i) =>
      node.kind === 'delegation' ? (
        <StepNode
          key={`${keyPrefix}-${i}`}
          node={node}
          turnStart={turn.startMs}
          depth={0}
          rootName={agentName}
        />
      ) : (
        <div key={`${keyPrefix}-${i}`} className='border-surface-sunken border-b px-3.5 py-2.5'>
          <StepNode node={node} turnStart={turn.startMs} depth={0} rootName={agentName} />
        </div>
      )
    );

  return (
    <div className='flex flex-col gap-3.5'>
      <TurnRule
        label={`Turn ${turn.index + 1}`}
        meta={turn.durationMs > 0 ? formatMs(turn.durationMs) : undefined}
        active={active}
        onClick={onSelect}
      />
      {turn.userMessage && <UserBubble message={turn.userMessage} />}

      {showSteps && (hasSteps || turn.error || inProgress) ? (
        <div className='flex gap-3.5'>
          <div className='flex w-7 flex-col items-center'>
            <AgentAvatar />
            <span className='bg-border w-0.5 flex-1' />
          </div>
          <div className='bg-card border-border flex min-w-0 flex-1 flex-col overflow-hidden rounded-card border'>
            {segments.map((segment, si) =>
              segment.kind === 'steps' ? (
                stepRows(segment.nodes, `s${si}`)
              ) : (
                <div
                  key={segment.reply.messageId ?? `r${si}`}
                  className='border-surface-sunken flex items-start gap-2.5 border-b px-3.5 py-3 last:border-b-0'
                >
                  <Icons.chatbot size={17} className='text-brand mt-0.5 shrink-0' />
                  <div className='flex min-w-0 flex-1 flex-col gap-1.5'>
                    <span className='text-ink-4 text-xs'>
                      {handlingAgent(segment.reply, agentName)} replied
                      <FunctionSourcePill message={segment.reply} />
                    </span>
                    <AgentBubble>
                      <ReplyText reply={segment.reply} />
                    </AgentBubble>
                  </div>
                  <span className='text-ink-5 shrink-0 font-mono text-label'>
                    {formatShortOffset(ts(segment.reply.timestamp) - turn.startMs)}
                  </span>
                </div>
              )
            )}
            {turn.error && (
              <div className='bg-danger-soft text-danger-text flex items-start gap-2.5 px-3.5 py-3 text-body'>
                <Icons.alertCircle size={17} className='mt-px shrink-0' />
                <div className='min-w-0 flex-1'>
                  <b className='font-semibold'>{agentName}</b> failed: {errorSummary(turn.error)}
                </div>
                <span className='shrink-0 font-mono text-label'>
                  {formatMs(turn.rootEnd?.latencyMs)}
                </span>
              </div>
            )}
            {inProgress && !lastReply && (
              <div className='text-ink-4 flex items-center gap-2 px-3.5 py-3 text-body'>
                <Icons.spinner size={15} className='animate-spin' /> {agentName} is still working…
              </div>
            )}
          </div>
        </div>
      ) : (
        <>
          {segments.map((segment, si) =>
            segment.kind === 'steps' ? (
              // Routing markers stay visible when steps are collapsed; the other steps around them
              // collapse into "N steps" rows in their place.
              splitAtRouting(segment.nodes).map((run, ri) =>
                run.kind === 'routing' ? (
                  <div key={`s${si}-m${ri}`} className='pl-[42px]'>
                    {run.node.kind === 'hop_cap' ? (
                      <HopCapRow event={run.node.event} />
                    ) : (
                      <RoutingRow event={run.node.event} />
                    )}
                  </div>
                ) : (
                  <CollapsedSteps key={`s${si}-c${ri}`} count={run.nodes.length}>
                    {stepRows(run.nodes, `cs${si}-${ri}`)}
                  </CollapsedSteps>
                )
              )
            ) : (
              <div key={segment.reply.messageId ?? `r${si}`} className='flex items-center gap-3.5'>
                <AgentAvatar />
                <div className='flex min-w-0 flex-col gap-1'>
                  <span className='text-ink-4 text-xs'>
                    {handlingAgent(segment.reply, agentName)}
                    <FunctionSourcePill message={segment.reply} />
                  </span>
                  <AgentBubble>
                    <ReplyText reply={segment.reply} />
                  </AgentBubble>
                </div>
                {!hasSteps && segment.reply === aiReplies.at(-1) && (
                  <span className='text-ink-5 text-xs max-md:hidden'>
                    {handlingAgent(segment.reply, agentName)} answered directly · no tools
                  </span>
                )}
              </div>
            )
          )}
        </>
      )}
      {!showSteps && turn.error && (
        <div className='text-danger-text flex items-center gap-2 pl-[42px] text-body'>
          <Icons.alertCircle size={15} /> {agentName} failed: {errorSummary(turn.error)}
        </div>
      )}
      {handoffItems.map((item, i) =>
        item.kind === 'marker' ? (
          <HandoffMarker key={`m-${i}`} event={item.event} />
        ) : isHumanAgentMessage(item.event) ? (
          <HumanAgentMessage key={item.event.messageId ?? `h-${i}`} message={item.event} />
        ) : (
          <HandoffNotice key={item.event.messageId ?? `n-${i}`} message={item.event} />
        )
      )}
    </div>
  );
}

/** Assistant rows before the first user message: `conversation.started` functions' opening messages. */
export function openingMessagesOf(preamble: IndexedEvent[]): MessageTimelineEvent[] {
  return preamble.flatMap(({ event }) =>
    event.type === 'message' &&
    event.role !== 'user' &&
    !isHumanAgentMessage(event) &&
    !isHandoffNotice(event)
      ? [event]
      : []
  );
}

export function OpeningMessages({
  messages,
  agentName
}: {
  messages: MessageTimelineEvent[];
  agentName: string;
}) {
  if (messages.length === 0) return null;
  return (
    <div className='flex flex-col gap-2.5'>
      {messages.map((message) => (
        <div key={message.messageId} className='flex items-start gap-3.5'>
          <AgentAvatar />
          <div className='flex min-w-0 flex-col gap-1'>
            <span className='text-ink-4 text-xs'>
              {handlingAgent(message, agentName)}
              <FunctionSourcePill message={message} />
            </span>
            <AgentBubble>
              <ReplyText reply={message} />
            </AgentBubble>
          </div>
        </div>
      ))}
    </div>
  );
}

export function PreambleRow({ preamble }: { preamble: IndexedEvent[] }) {
  const [open, setOpen] = useState(false);
  const seeds = preamble.filter(({ event }) => event.type === 'state_update');
  if (seeds.length === 0) return null;
  return (
    <div className='text-ink-4 text-xs'>
      <button type='button' onClick={() => setOpen((o) => !o)} className='flex items-center gap-1'>
        {open ? <Icons.chevronDown size={12} /> : <Icons.chevronRight size={12} />}
        Initial state ({seeds.length})
      </button>
      {open && (
        <div className='mt-2 flex flex-col gap-1'>
          {seeds.map(({ event, index }) =>
            event.type === 'state_update' ? (
              <div key={index} className='font-mono text-xs'>
                <span className='text-ink-3'>{event.variableName}</span> ={' '}
                <span className='text-ink'>{inlineValue(event.afterValue)}</span>
              </div>
            ) : null
          )}
        </div>
      )}
    </div>
  );
}
