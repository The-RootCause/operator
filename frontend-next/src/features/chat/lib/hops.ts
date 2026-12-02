// Pure bookkeeping for one streamed chat turn that can run several agent hops (docs/agent-routing.md):
// the SSE `agent` event starts a hop, every `token` until the next `agent` belongs to that hop's agent,
// and each hop that produced text becomes its own reply attributed to its agent. `message.done`'s
// `fullResponse` (hop texts joined by a blank line) is only the fallback when no token streamed.

import type { AgentRef } from '@/types/platform';

export interface HopReply {
  agent: AgentRef | null;
  text: string;
}

export interface TurnHops {
  /** The agent of the hop currently streaming (null before the first `agent` event / older backends). */
  agent: AgentRef | null;
  /** Text streamed so far in the current hop. */
  buffer: string;
  /** Replies of finished hops, in order. */
  replies: HopReply[];
}

export const EMPTY_TURN: TurnHops = { agent: null, buffer: '', replies: [] };

function commit(state: TurnHops): HopReply[] {
  return state.buffer.trim()
    ? [...state.replies, { agent: state.agent, text: state.buffer }]
    : state.replies;
}

/** SSE `agent`: the previous hop's text (if any) becomes a reply; the new agent takes over. */
export function startHop(state: TurnHops, agent: AgentRef | null): TurnHops {
  return { agent, buffer: '', replies: commit(state) };
}

/** SSE `token`. */
export function appendToken(state: TurnHops, token: string): TurnHops {
  return { ...state, buffer: state.buffer + token };
}

/**
 * SSE `message.done`: every hop's reply. When nothing streamed at all (e.g. a reply that only arrived
 * in `fullResponse`), the full response is the single reply, attributed to the last agent.
 */
export function finishTurn(state: TurnHops, fullResponse: string): HopReply[] {
  const replies = commit(state);
  if (replies.length === 0 && fullResponse.trim())
    return [{ agent: state.agent, text: fullResponse }];
  return replies;
}

const str = (x: unknown) => (typeof x === 'string' && x.length > 0 ? x : null);

/** Normalizes an SSE agent ref payload (`{id, slug, name}`, any of them possibly missing). */
export function toAgentRef(value: unknown): AgentRef | null {
  if (!value || typeof value !== 'object') return null;
  const v = value as Record<string, unknown>;
  const ref = { id: str(v.id), slug: str(v.slug), name: str(v.name) };
  return ref.id || ref.slug || ref.name ? ref : null;
}
