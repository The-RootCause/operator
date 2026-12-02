'use client';

import { useMutation } from '@tanstack/react-query';
import { apiFetch } from '@/lib/platform-api/client';
import { API_BASE_URL } from '@/lib/platform-api/config';
import type { AgentRef } from '@/types/platform';
import { toAgentRef } from './lib/hops';

/**
 * Real backend contract (backend/platform-api/.../ConversationController.java):
 *   POST /api/v1/environments/{envId}/agents/{agentId}/conversations {state?} -> {id, state, openingMessages?}
 *   POST /api/v1/environments/{envId}/conversations {state?}                   -> same (main agent)
 *   GET  /api/v1/conversations/{id}/messages/stream?message=<text>   -> SSE stream
 *
 * Named SSE events: `token` (raw text payload), `tool_call.start` / `tool_call.end` /
 * `delegation.start` (JSON payloads), `message.done`, `error`, and agent routing
 * (docs/agent-routing.md): `agent` (a hop starts — following tokens belong to that agent),
 * `agent_transfer`, `agent_return`, `hop_cap_reached`. `error` may name the failing hop's `agent`. EventSource only supports GET
 * with no body, so the message has to be the `?message=` query param (documented on the backend
 * controller itself).
 */

/**
 * `state` is the conversation's effective initial state (declared defaults < the request's `state`).
 * `openingMessages`: assistant messages produced by `conversation.started` functions, in order —
 * shown before the first user message. Absent on older backends.
 */
export interface StartConversationResponse {
  id: string;
  state: Record<string, unknown>;
  openingMessages?: OpeningMessage[];
}

/** One opening assistant message of a new conversation (from a `conversation.started` function). */
export interface OpeningMessage {
  id: string;
  content: string;
  functionSlug: string | null;
  createdAt: string;
}

/** Start request: initial state plus an optional replay clock pin (creation-only). */
export interface StartConversationInput {
  state?: Record<string, unknown>;
  /** ISO-8601 instant the conversation clock reads at creation. */
  clockOverride?: string;
  /** `true` = the conversation clock never advances. */
  clockFrozen?: boolean;
}

/**
 * Optional `state` = initial `{{state.*}}` values; optional `clockOverride`/`clockFrozen` pin the
 * conversation clock that every `system.*` variable reads. Invalid input is a 400 `{errorCode,
 * message, field}` with `field` = `state`, `state.<key>`, `clockOverride` or `clockFrozen` (read it
 * with `getFieldError`).
 */
export function useStartConversation(envId: string, agentId: string) {
  return useMutation({
    mutationFn: (input: StartConversationInput = {}) => startAgentConversation(envId, agentId, input)
  });
}

function startBody(input: StartConversationInput): StartConversationInput | undefined {
  const body: StartConversationInput = {};
  if (input.state && Object.keys(input.state).length > 0) body.state = input.state;
  if (input.clockOverride) body.clockOverride = input.clockOverride;
  if (input.clockFrozen) body.clockFrozen = true;
  return Object.keys(body).length > 0 ? body : undefined;
}

/** `POST /environments/{envId}/agents/{agentId}/conversations` — start with a specific agent. */
export const startAgentConversation = (envId: string, agentId: string, input: StartConversationInput = {}) =>
  apiFetch<StartConversationResponse>(`/environments/${envId}/agents/${agentId}/conversations`, {
    method: 'POST',
    body: startBody(input)
  });

/**
 * `POST /environments/{envId}/conversations` — start with the environment's main agent. Same
 * response shape (incl. `openingMessages`). No UI caller yet: the test chats start per agent (the
 * environment overview passes the main agent's id explicitly).
 */
export const startEnvironmentConversation = (envId: string, input: StartConversationInput = {}) =>
  apiFetch<StartConversationResponse>(`/environments/${envId}/conversations`, {
    method: 'POST',
    body: startBody(input)
  });

/** `GET`/`PATCH /api/v1/conversations/{id}/state` — PATCH merges (`null` removes a key). */
export interface ConversationStateResponse {
  conversationId: string;
  state: Record<string, unknown>;
}

export const getConversationState = (conversationId: string) =>
  apiFetch<ConversationStateResponse>(`/conversations/${conversationId}/state`);

export const patchConversationState = (conversationId: string, state: Record<string, unknown>) =>
  apiFetch<ConversationStateResponse>(`/conversations/${conversationId}/state`, { method: 'PATCH', body: { state } });

export type ChatStreamEvent =
  | { type: 'token'; token: string }
  | { type: 'tool_call.start'; id: string; toolName: string; args?: unknown }
  /** `latencyMs`: the tool's real server-side execution time (`ChatEvent.ToolCallEndEvent`). */
  | { type: 'tool_call.end'; id: string; result?: unknown; latencyMs?: number }
  | { type: 'delegation.start'; childAgentSlug: string }
  | { type: 'message.done'; fullResponse: string }
  /** Human handoff: `relayed` (the message went to the human agent; the AI did not answer) or `requested`. */
  | { type: 'handoff'; phase: 'relayed' | 'requested'; traces?: HandoffTrace[] }
  /** A hop starts: every token until the next `agent` event belongs to this agent. */
  | { type: 'agent'; agent: AgentRef | null; hop: number }
  /** `transfer_to_<slug>` / `return_to_caller` (or a one-shot direct-tool agent popping itself). */
  | {
      type: 'agent_transfer' | 'agent_return';
      from: AgentRef | null;
      to: AgentRef | null;
      reason: string | null;
      capped: boolean;
      oneShot: boolean;
    }
  /**
   * The routing loop hit its hop cap. `fallback`: no hop produced text, so the reply was replaced by
   * the configured neutral fallback message.
   */
  | { type: 'hop_cap_reached'; hops: number; maxHops: number; agent: AgentRef | null; fallback: boolean }
  /** `agent`/`hop`: the hop that failed (newer backends) — attribute the error to it, not the root agent. */
  | { type: 'error'; message: string; agent?: AgentRef | null; hop?: number }
  | { type: 'connection-error' };

/** Parses an `agent` / `agent_transfer` / `agent_return` SSE payload; `null` for anything malformed. */
export function parseRoutingStreamEvent(name: 'agent' | 'agent_transfer' | 'agent_return', data: string): ChatStreamEvent | null {
  let payload: Record<string, unknown>;
  try {
    const parsed: unknown = JSON.parse(data);
    if (!parsed || typeof parsed !== 'object') return null;
    payload = parsed as Record<string, unknown>;
  } catch {
    return null;
  }
  if (name === 'agent') {
    return { type: 'agent', agent: toAgentRef(payload.agent), hop: typeof payload.hop === 'number' ? payload.hop : 1 };
  }
  return {
    type: name,
    from: toAgentRef(payload.from),
    to: toAgentRef(payload.to),
    reason: typeof payload.reason === 'string' && payload.reason.length > 0 ? payload.reason : null,
    capped: payload.capped === true,
    oneShot: payload.oneShot === true
  };
}

/** Parses a `hop_cap_reached` SSE payload; `null` for anything malformed. */
export function parseHopCapEvent(data: string): ChatStreamEvent | null {
  try {
    const payload: unknown = JSON.parse(data);
    if (!payload || typeof payload !== 'object') return null;
    const p = payload as Record<string, unknown>;
    if (typeof p.hops !== 'number' || typeof p.maxHops !== 'number') return null;
    return { type: 'hop_cap_reached', hops: p.hops, maxHops: p.maxHops, agent: toAgentRef(p.agent), fallback: p.fallback === true };
  } catch {
    return null;
  }
}

/** Parses a named `error` SSE payload (`{message, agent?, hop?}`); a non-JSON payload is the message. */
export function parseErrorEvent(data: string): Extract<ChatStreamEvent, { type: 'error' }> {
  try {
    const payload: unknown = JSON.parse(data);
    if (payload && typeof payload === 'object') {
      const p = payload as Record<string, unknown>;
      return {
        type: 'error',
        message: typeof p.message === 'string' ? p.message : 'The turn failed.',
        agent: toAgentRef(p.agent),
        ...(typeof p.hop === 'number' ? { hop: p.hop } : {})
      };
    }
  } catch {
    // fall through
  }
  return { type: 'error', message: data };
}

/**
 * Opens the real SSE stream for one turn. Returns a cleanup function (closes the EventSource) —
 * call it on unmount / before starting a new turn. `withCredentials: true` is required: this is
 * the httpOnly session-cookie BFF pattern, same as `apiFetch`'s `credentials: 'include'`.
 */
export function streamConversationTurn(conversationId: string, message: string, onEvent: (event: ChatStreamEvent) => void): () => void {
  const url = `${API_BASE_URL}/conversations/${conversationId}/messages/stream?message=${encodeURIComponent(message)}`;
  const source = new EventSource(url, { withCredentials: true });

  source.addEventListener('token', (e: MessageEvent) => onEvent({ type: 'token', token: e.data }));
  source.addEventListener('tool_call.start', (e: MessageEvent) => {
    const payload = JSON.parse(e.data) as { id: string; toolName: string; args?: unknown };
    onEvent({ type: 'tool_call.start', ...payload });
  });
  source.addEventListener('tool_call.end', (e: MessageEvent) => {
    const payload = JSON.parse(e.data) as { id: string; result?: unknown; latencyMs?: number };
    onEvent({ type: 'tool_call.end', ...payload });
  });
  source.addEventListener('delegation.start', (e: MessageEvent) => {
    const payload = JSON.parse(e.data) as { childAgentSlug: string };
    onEvent({ type: 'delegation.start', ...payload });
  });
  source.addEventListener('handoff', (e: MessageEvent) => {
    const payload = JSON.parse(e.data) as { phase: 'relayed' | 'requested'; traces?: HandoffTrace[] };
    onEvent({ type: 'handoff', ...payload });
  });
  for (const name of ['agent', 'agent_transfer', 'agent_return'] as const) {
    source.addEventListener(name, (e: MessageEvent) => {
      const event = parseRoutingStreamEvent(name, e.data);
      if (event) onEvent(event);
    });
  }
  source.addEventListener('hop_cap_reached', (e: MessageEvent) => {
    const event = parseHopCapEvent(e.data);
    if (event) onEvent(event);
  });
  source.addEventListener('message.done', (e: MessageEvent) => {
    const payload = JSON.parse(e.data) as { fullResponse: string };
    onEvent({ type: 'message.done', ...payload });
    source.close();
  });
  source.addEventListener('error', (e: MessageEvent) => {
    // A named `error` SSE event (backend-reported failure, e.g. the model call itself failed) has
    // `e.data`; a raw EventSource connection error (never even reached the server, or the
    // connection dropped) does not — both close the stream, but only the former has a message to
    // show.
    if (e.data) {
      onEvent(parseErrorEvent(e.data));
    } else {
      onEvent({ type: 'connection-error' });
    }
    source.close();
  });

  return () => source.close();
}

/** A V4-shaped trace carried by handoff events (`{type, payload}`). */
export interface HandoffTrace {
  type: string;
  payload: {
    message?: string;
    event?: string;
    image?: string;
    visualType?: string;
    humanAgent?: { id?: string | null; name?: string | null; avatarUrl?: string | null };
    agent?: { name?: string; imageUrl?: string | null };
    file?: { url: string; filename?: string | null; mimeType?: string | null; size?: number | null };
  };
}

/** One live handoff event (`GET /conversations/{id}/handoff/stream`, backend `HandoffEventPublisher`). */
export interface HandoffLiveEvent {
  kind: 'requested' | 'started' | 'message' | 'file' | 'ended' | 'failed' | 'relay_failed';
  traces: HandoffTrace[];
  data: Record<string, unknown>;
  at: string;
}

/** Subscribes to a conversation's live handoff events; returns the cleanup function. */
export function subscribeHandoffEvents(conversationId: string, onEvent: (event: HandoffLiveEvent) => void): () => void {
  const source = new EventSource(`${API_BASE_URL}/conversations/${conversationId}/handoff/stream`, { withCredentials: true });
  source.addEventListener('handoff', (e: MessageEvent) => onEvent(JSON.parse(e.data) as HandoffLiveEvent));
  return () => source.close();
}

/** Hands the conversation back to the AI (`POST /conversations/{id}/handoff/end`). */
export const endHandoff = (conversationId: string) =>
  apiFetch<unknown>(`/conversations/${conversationId}/handoff/end`, { method: 'POST' });
