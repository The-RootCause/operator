import type { TimelineEvent } from '@/types/platform';
import type { RichEvent } from './turns';
import { hopCapSummary, routingSummary, routingTitle } from './routing';
import { replyCheckSummary } from './reply-check';

/** `requested` -> `requested`, `relay_failed` -> `relay failed`. */
function handoffKindLabel(kind: string): string {
  return kind.replaceAll('_', ' ');
}

export function eventLabel(event: TimelineEvent): string {
  switch (event.type) {
    case 'conversation_init':
      return 'Conversation started';
    case 'handoff':
      return `Human handoff — ${handoffKindLabel(event.kind)}`;
    case 'message':
      return `${event.role === 'user' ? 'User' : 'Assistant'} message`;
    case 'tool_call':
      return `Tool call — ${event.toolName ?? 'unknown tool'}`;
    case 'kb_retrieval':
      return `Knowledge base retrieval (${event.sourceCount} source${event.sourceCount === 1 ? '' : 's'})`;
    case 'state_update':
      return `State updated — ${event.variableName}`;
    case 'agent_invocation_start':
      return event.isRoot
        ? `${event.agentName ?? 'Agent'} started thinking`
        : `Delegating to ${event.agentName ?? event.agentSlug}`;
    case 'agent_invocation_end':
      if (event.error) return `${event.agentName ?? event.agentSlug ?? 'Agent'} failed`;
      return event.isRoot
        ? `${event.agentName ?? 'Agent'} finished`
        : `${event.agentName ?? event.agentSlug} returned`;
    case 'agent_transfer':
    case 'agent_return':
      return routingTitle(event);
    case 'reply_check':
      return replyCheckSummary(event);
    case 'hop_cap_reached':
      return hopCapSummary(event);
  }
}

/** Same formatting as `timeline-view.tsx`'s own `formatDuration` — kept as a local copy rather than
 * a shared import since neither file exports the other any utilities today and this one-liner
 * isn't worth a new shared module for. */
function formatDuration(ms: number | null): string {
  if (ms === null || ms === undefined) return '';
  if (ms < 1000) return `${ms}ms`;
  return `${(ms / 1000).toFixed(1)}s`;
}

function formatClockTime(iso: string): string {
  const d = new Date(iso);
  return Number.isNaN(d.getTime())
    ? iso
    : d.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit', second: '2-digit' });
}

/** Plain-English execution-log phrasing — deliberately mirrors CARTO Workflows' "Messages" panel
 * ("Started execution of component 'ST_GEOCODE' at 7:55:15 PM" / "Finished execution of component
 * 'ST_GEOCODE' (Running time: 1.84s)") rather than `eventLabel`'s terser scrubber-tooltip phrasing
 * above — this is a persistent log meant to read as a narrated history, not a one-line label. */
export function logLine(event: TimelineEvent): string {
  const time = formatClockTime(event.timestamp);
  switch (event.type) {
    case 'conversation_init':
      return `Conversation started at ${time}`;
    case 'handoff':
      return `Human handoff ${handoffKindLabel(event.kind)} at ${time}`;
    case 'message':
      return `${event.role === 'user' ? 'User' : 'Assistant'} sent a message at ${time}`;
    case 'tool_call':
      return event.error
        ? `Tool '${event.toolName ?? 'unknown'}' failed at ${time}: ${event.error}`
        : `Called tool '${event.toolName ?? 'unknown'}' at ${time}${event.latencyMs !== null ? ` (Running time: ${formatDuration(event.latencyMs)})` : ''}`;
    case 'kb_retrieval':
      return `Retrieved ${event.sourceCount} source${event.sourceCount === 1 ? '' : 's'} from knowledge base at ${time}`;
    case 'state_update':
      return `State '${event.variableName}' updated at ${time}`;
    case 'agent_invocation_start': {
      const name = event.agentName ?? event.agentSlug ?? 'agent';
      return event.isRoot
        ? `Started execution of '${name}' at ${time}`
        : `Started delegation to '${name}' at ${time}`;
    }
    case 'agent_invocation_end': {
      const name = event.agentName ?? event.agentSlug ?? 'agent';
      if (event.error) return `Execution of '${name}' failed at ${time}: ${event.error}`;
      const duration =
        event.latencyMs !== null ? ` (Running time: ${formatDuration(event.latencyMs)})` : '';
      return event.isRoot
        ? `Finished execution of '${name}'${duration}`
        : `Finished delegation to '${name}'${duration}`;
    }
    case 'agent_transfer':
    case 'agent_return':
      return `${routingSummary(event)} at ${time}`;
    case 'reply_check':
      return `${replyCheckSummary(event)} at ${time}`;
    case 'hop_cap_reached':
      return `${hopCapSummary(event)} at ${time}`;
  }
}

/** Short rail labels in the design's voice ("Oracle turn started", "User message saved"). */
export function railTitle(event: RichEvent): string {
  switch (event.type) {
    case 'conversation_init':
      return 'Conversation started';
    case 'message':
      return event.role === 'user' ? 'User message saved' : 'Agent reply saved';
    case 'tool_call':
      return event.error
        ? `${event.toolName ?? 'Tool'} call failed`
        : `Called ${event.toolName ?? 'tool'}`;
    case 'kb_retrieval':
      return `Retrieved ${event.sourceCount} source${event.sourceCount === 1 ? '' : 's'}`;
    case 'state_update':
      return `State ${event.variableName} updated`;
    case 'agent_invocation_start': {
      const name = event.agentName ?? event.agentSlug ?? 'Agent';
      return event.isRoot ? `${name} turn started` : `Handed off to ${name}`;
    }
    case 'agent_invocation_end': {
      const name = event.agentName ?? event.agentSlug ?? 'Agent';
      if (event.error) return event.isRoot ? `${name} turn failed` : `${name} failed`;
      return event.isRoot ? `${name} turn finished` : `${name} returned`;
    }
    case 'handoff':
      return `Human handoff ${handoffKindLabel(event.kind)}`;
    case 'agent_transfer':
    case 'agent_return':
      return routingTitle(event);
    case 'reply_check':
      return replyCheckSummary(event);
    case 'hop_cap_reached':
      return hopCapSummary(event);
  }
}

/** Parses a recorded provider error body (`{"error": {…}, "status": 401}`) for the callout + raw view. */
export function parseErrorBody(error: string): { status?: number; code?: string; raw: unknown } {
  try {
    const parsed = JSON.parse(error.trim()) as {
      status?: number;
      error?: { code?: string; type?: string };
    };
    return { status: parsed.status, code: parsed.error?.code, raw: parsed };
  } catch {
    return { raw: error };
  }
}

/** Agent-card subtitle for a failed root turn: `Model call failed (401)` when the body carries a status. */
export function failureSubtitle(error: string): string {
  const { status } = parseErrorBody(error);
  return status ? `Model call failed (${status})` : 'Turn failed';
}
