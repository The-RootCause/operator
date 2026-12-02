// Pure, framework-free reconstruction of true delegation nesting out of a flat, chronologically-
// ordered run of non-root, non-message `TimelineEvent`s — the backend deliberately flattens every
// trace's `parentTraceId` to the conversation's ROOT trace regardless of real delegation depth
// (confirmed backend behavior, not a bug, not being changed), so nesting can never be read off
// `parentTraceId` directly. What IS reliable: `AgentInvocationStartEvent`/`AgentInvocationEndEvent`
// arrive in genuine chronological start/end pairs, because delegation
// (`DelegatingSubagentTool.runToCompletion`) is synchronous — every event recorded while a
// delegation is in flight is necessarily nested inside it, and a delegation's own end event only
// ever fires after everything nested inside it has already happened. That makes a plain stack
// reconstruction correct: push a new frame on every `agent_invocation_start`, attach every event
// seen while a frame is on top of the stack as that frame's child, and pop the frame on its
// matching `agent_invocation_end`.
//
// Only ever called with the non-root event buffer `timeline-view.tsx` already builds — root
// `agent_invocation_start`/`_end` events (the whole-turn markers) are pulled out into `TurnDivider`s
// before this ever runs, and `message` events are a wholly separate render path — so every
// `agent_invocation_start`/`_end` this function sees is a real delegation, never the root turn.

import type { TimelineEvent } from '@/types/platform';

export type NonMessageEvent = Exclude<TimelineEvent, { type: 'message' }>;

export interface ToolCallActivityNode {
  kind: 'tool_call';
  event: Extract<TimelineEvent, { type: 'tool_call' }>;
}

export interface KbRetrievalActivityNode {
  kind: 'kb_retrieval';
  event: Extract<TimelineEvent, { type: 'kb_retrieval' }>;
}

export interface StateUpdateActivityNode {
  kind: 'state_update';
  event: Extract<TimelineEvent, { type: 'state_update' }>;
}

export interface DelegationActivityNode {
  kind: 'delegation';
  start: Extract<TimelineEvent, { type: 'agent_invocation_start' }>;
  /** `null` while the delegation is still in flight — its matching end event hasn't arrived yet
   * (e.g. the tail of a still-running conversation, or a turn that errored out mid-delegation). */
  end: Extract<TimelineEvent, { type: 'agent_invocation_end' }> | null;
  children: ActivityNode[];
}

/** An agent transfer / return marker (docs/agent-routing.md) — always a top-level step of its turn. */
export interface RoutingActivityNode {
  kind: 'routing';
  event: Extract<TimelineEvent, { type: 'agent_transfer' | 'agent_return' }>;
}

/** A reply check (`runtime.guardrails`) on the turn's final reply — always a top-level step of its turn. */
export interface ReplyCheckActivityNode {
  kind: 'reply_check';
  event: Extract<TimelineEvent, { type: 'reply_check' }>;
}

/** The turn hit its hop cap (`hop_cap_reached`) — a neutral top-level marker, like routing. */
export interface HopCapActivityNode {
  kind: 'hop_cap';
  event: Extract<TimelineEvent, { type: 'hop_cap_reached' }>;
}

export type ActivityNode =
  | ToolCallActivityNode
  | KbRetrievalActivityNode
  | StateUpdateActivityNode
  | DelegationActivityNode
  | RoutingActivityNode
  | ReplyCheckActivityNode
  | HopCapActivityNode;

export function buildNestedActivity(events: NonMessageEvent[]): ActivityNode[] {
  const roots: ActivityNode[] = [];
  const stack: DelegationActivityNode[] = [];

  const attach = (node: ActivityNode) => {
    const parent = stack.at(-1);
    if (parent) parent.children.push(node);
    else roots.push(node);
  };

  for (const event of events) {
    switch (event.type) {
      case 'agent_invocation_start': {
        const node: DelegationActivityNode = { kind: 'delegation', start: event, end: null, children: [] };
        attach(node);
        stack.push(node);
        break;
      }
      case 'agent_invocation_end': {
        // Pop the innermost open frame — synchronous delegation guarantees it's the matching one.
        // An end event with no open frame on the stack (malformed/unexpected input) is a no-op
        // rather than a throw: this reconstruction must never crash the transcript view.
        const frame = stack.pop();
        if (frame) frame.end = event;
        break;
      }
      case 'tool_call':
        attach({ kind: 'tool_call', event });
        break;
      case 'kb_retrieval':
        attach({ kind: 'kb_retrieval', event });
        break;
      case 'state_update':
        attach({ kind: 'state_update', event });
        break;
      case 'agent_transfer':
      case 'agent_return':
        // Routing happens between hops of the conversation's own agents, never inside a delegation.
        roots.push({ kind: 'routing', event });
        break;
      case 'reply_check':
        // Runs on the reply the customer receives, after any delegation has returned.
        roots.push({ kind: 'reply_check', event });
        break;
      case 'hop_cap_reached':
        roots.push({ kind: 'hop_cap', event });
        break;
    }
  }

  // Any frames left on the stack are still open (in-progress delegations) — they're already
  // attached to their parent/root, so nothing further to do; their `end` simply stays `null`.
  return roots;
}
