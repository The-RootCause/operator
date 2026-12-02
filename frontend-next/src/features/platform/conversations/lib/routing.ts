// Pure helpers for agent routing in a conversation (docs/agent-routing.md): transfer / return
// markers, which agent handled a reply or step, and the conversation-level derived values the
// detail view's right rail shows. Framework-free and unit-tested (`routing.test.ts`).

import type {
  AgentAttribution,
  AgentRef,
  AgentRoutingTimelineEvent,
  TimelineEvent
} from '@/types/platform';

export type RoutingEvent = AgentRoutingTimelineEvent;

export function isRoutingEvent(event: { type: string }): event is RoutingEvent {
  return event.type === 'agent_transfer' || event.type === 'agent_return';
}

/** Display name of an agent ref: name, else slug, else the fallback. */
export function agentLabel(ref: Partial<AgentRef> | null | undefined, fallback = 'Agent'): string {
  return ref?.name?.trim() || ref?.slug?.trim() || fallback;
}

/** The agent that handled a reply/step, falling back to the conversation's root agent. */
export function handlingAgent(event: AgentAttribution, rootName: string): string {
  return event.agentName?.trim() || event.agentSlug?.trim() || rootName;
}

/** Short flags shown next to a routing marker. */
export function routingFlags(event: Pick<RoutingEvent, 'capped' | 'oneShot' | 'reset'>): string[] {
  const flags: string[] = [];
  if (event.capped) flags.push('hop cap');
  if (event.oneShot) flags.push('one-shot');
  if (event.reset) flags.push('reset');
  return flags;
}

/** "Transferred to Billing", "Returned to Front desk", "Transfer to Billing stopped (hop cap)". */
export function routingTitle(event: RoutingEvent): string {
  const to = agentLabel({ name: event.toAgentName, slug: event.toAgentSlug }, 'agent');
  if (event.type === 'agent_transfer')
    return event.capped ? `Transfer to ${to} stopped by the hop cap` : `Transferred to ${to}`;
  if (event.reset) return `Reset to ${to}`;
  return `Returned to ${to}`;
}

/** Same as {@link routingTitle} plus the reason: "Transferred to Billing — invoice question". */
export function routingSummary(event: RoutingEvent): string {
  const title = routingTitle(event);
  return event.reason ? `${title} — ${event.reason}` : title;
}

/** Live-chat variant: the SSE `agent_transfer` / `agent_return` payloads. */
export interface RoutingStreamPayload {
  from?: Partial<AgentRef> | null;
  to?: Partial<AgentRef> | null;
  reason?: string | null;
  capped?: boolean;
  oneShot?: boolean;
}

export function routingStreamSummary(
  kind: 'transfer' | 'return',
  payload: RoutingStreamPayload
): string {
  const to = agentLabel(payload.to, 'agent');
  const title =
    kind === 'transfer'
      ? payload.capped
        ? `Transfer to ${to} stopped by the hop cap`
        : `Transferred to ${to}`
      : `Returned to ${to}${payload.oneShot ? ' (one-shot)' : ''}`;
  return payload.reason ? `${title} — ${payload.reason}` : title;
}

/** "Hop limit reached (4/4)" — the hop-cap marker (timeline `hop_cap_reached` / SSE event). */
export function hopCapTitle(event: { hops: number; maxHops: number }): string {
  return `Hop limit reached (${event.hops}/${event.maxHops})`;
}

/** {@link hopCapTitle} plus "· fallback reply" when the reply was replaced by the fallback message. */
export function hopCapSummary(event: { hops: number; maxHops: number; fallback: boolean }): string {
  return event.fallback ? `${hopCapTitle(event)} · fallback reply` : hopCapTitle(event);
}

export interface InvolvedAgent {
  key: string;
  name: string;
  role: 'root' | 'transfer' | 'delegate';
  /** Replies (root/transfer) or hand-offs (delegate). */
  count: number;
}

export interface ConversationDerived {
  messages: number;
  userMessages: number;
  replies: number;
  toolCalls: number;
  toolErrors: number;
  kbRetrievals: number;
  stateWrites: number;
  delegations: number;
  transfers: number;
  returns: number;
  agents: InvolvedAgent[];
}

/**
 * Counts and the agents involved across the whole conversation. The root agent is always first;
 * agents that answered a hop after a transfer are `transfer`, delegated children are `delegate`.
 */
export function deriveConversation(
  events: { type: string }[],
  root: { name: string; slug?: string | null }
): ConversationDerived {
  const out: ConversationDerived = {
    messages: 0,
    userMessages: 0,
    replies: 0,
    toolCalls: 0,
    toolErrors: 0,
    kbRetrievals: 0,
    stateWrites: 0,
    delegations: 0,
    transfers: 0,
    returns: 0,
    agents: []
  };
  const rootKey = root.slug || root.name;
  const agents = new Map<string, InvolvedAgent>([
    [rootKey, { key: rootKey, name: root.name, role: 'root', count: 0 }]
  ]);
  const bump = (
    key: string | null | undefined,
    name: string | null | undefined,
    role: InvolvedAgent['role']
  ) => {
    const k = key || name || rootKey;
    const prev = agents.get(k);
    if (prev) prev.count += 1;
    else agents.set(k, { key: k, name: name || k, role, count: 1 });
  };

  for (const raw of events) {
    const event = raw as TimelineEvent;
    switch (event.type) {
      case 'message':
        out.messages += 1;
        if (event.role === 'user') out.userMessages += 1;
        else if (event.role === 'assistant') {
          out.replies += 1;
          bump(event.agentSlug, event.agentName, 'transfer');
        }
        break;
      case 'tool_call':
        out.toolCalls += 1;
        if (event.error) out.toolErrors += 1;
        break;
      case 'kb_retrieval':
        out.kbRetrievals += 1;
        break;
      case 'state_update':
        out.stateWrites += 1;
        break;
      case 'agent_invocation_start':
        if (!event.isRoot) {
          out.delegations += 1;
          bump(event.agentSlug, event.agentName, 'delegate');
        }
        break;
      case 'agent_transfer':
        if (!event.capped) out.transfers += 1;
        break;
      case 'agent_return':
        out.returns += 1;
        break;
    }
  }
  out.agents = Array.from(agents.values());
  return out;
}

/** Latest value per state key from the timeline (fallback when the live state can't be fetched). */
export function stateFromEvents(events: { type: string }[]): Record<string, unknown> {
  const state: Record<string, unknown> = {};
  for (const raw of events) {
    const event = raw as TimelineEvent;
    if (event.type === 'state_update') {
      if (event.afterValue === null || event.afterValue === undefined)
        delete state[event.variableName];
      else state[event.variableName] = event.afterValue;
    }
  }
  return state;
}
