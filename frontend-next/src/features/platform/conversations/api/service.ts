'use client';

// Real backend calls via the typed client. Conversation debug/transcript viewer.
// Backend endpoints:
// `GET .../environments/{envId}/conversations` (environment-scoped list, filterable by agent/tool/
// subagent/date-range — see `ConversationFilters` below; predates the checked-in OpenAPI snapshot,
// same `as any` cast treatment `tool-call-history/api/service.ts` already gives its own not-yet-
// generated endpoint), `GET .../conversations/{id}/timeline` (one conversation's full ordered event
// timeline), and `GET .../environments/{envId}/agents/{agentId}/graph` (the x-ray view's static
// node/edge data) — see `backend/platform-api/src/main/java/com/platform/api/controller/
// {ConversationController, AgentGraphController}.java`.
//
// Conversations belong to the environment/project, not to a single agent — a conversation's root
// agent is just one filterable dimension (see root CLAUDE.md discussion). The OLD per-agent-nested
// listing endpoint (`GET .../environments/{envId}/agents/{agentId}/conversations`) no longer exists
// on the backend at all.

import { platformApi } from '@/lib/platform-api/typed-client';
import type {
  ActiveAgentView,
  AgentGraph,
  ConversationSummary,
  ConversationSystemVariables,
  ConversationTimeline
} from '@/types/platform';

/** All optional — mirrors the backend's query params exactly, same names. */
export interface ConversationFilters {
  agentId?: string;
  /** Exact match against a directly-called tool's slug, server-side. */
  toolName?: string;
  /** Exact match against a delegated subagent's slug, server-side. */
  subagentSlug?: string;
  /** ISO-8601 instant. */
  from?: string;
  /** ISO-8601 instant. */
  to?: string;
}

export async function getConversations(envId: string, filters: ConversationFilters = {}): Promise<ConversationSummary[]> {
  const get = platformApi.GET as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await get('/api/v1/environments/{envId}/conversations', {
    params: {
      path: { envId },
      query: {
        agentId: filters.agentId,
        toolName: filters.toolName,
        subagentSlug: filters.subagentSlug,
        from: filters.from,
        to: filters.to
      }
    }
  });
  if (error) throw error;
  return (data ?? []) as ConversationSummary[];
}

export async function getConversationTimeline(conversationId: string): Promise<ConversationTimeline> {
  const { data, error } = await platformApi.GET('/api/v1/conversations/{id}/timeline', {
    params: { path: { id: conversationId } }
  });
  if (error) throw error;
  return data as unknown as ConversationTimeline;
}

export async function getAgentGraph(envId: string, agentId: string): Promise<AgentGraph> {
  const { data, error } = await platformApi.GET('/api/v1/environments/{envId}/agents/{agentId}/graph', {
    params: { path: { envId, agentId } }
  });
  if (error) throw error;
  return data as unknown as AgentGraph;
}

/**
 * `GET /api/v1/conversations/{id}/system-variables` → `{values, clock}` — the read-only `system.*`
 * values as they read right now (computed per request from the conversation clock, never stored).
 */
export async function getConversationSystemVariables(conversationId: string): Promise<ConversationSystemVariables> {
  const { data, error } = await platformApi.GET('/api/v1/conversations/{id}/system-variables', {
    params: { path: { id: conversationId } }
  });
  if (error) throw error;
  // The spec types `values`/`clock` as opaque objects (Jackson ObjectNode); see the hand-authored type.
  return data as unknown as ConversationSystemVariables;
}

// Agent routing (docs/agent-routing.md) — `ConversationController.activeAgent`/`resetActiveAgent` and
// the state read. Response types are hand-authored from the Java DTOs
// (`ActiveAgentService.ActiveAgentView`, `ConversationStateResponse`) for their non-optional fields.

export async function getActiveAgent(conversationId: string): Promise<ActiveAgentView> {
  const { data, error } = await platformApi.GET('/api/v1/conversations/{id}/active-agent', {
    params: { path: { id: conversationId } }
  });
  if (error) throw error;
  return data as unknown as ActiveAgentView;
}

/** Pops the active-agent stack to the root agent (the next turn is answered by the root agent). */
export async function resetActiveAgent(conversationId: string): Promise<ActiveAgentView> {
  const { data, error } = await platformApi.POST('/api/v1/conversations/{id}/active-agent/reset', {
    params: { path: { id: conversationId } }
  });
  if (error) throw error;
  return data as unknown as ActiveAgentView;
}

/** The conversation's current `{{state.*}}` values (`GET /api/v1/conversations/{id}/state`). */
export async function getConversationStateValues(conversationId: string): Promise<Record<string, unknown>> {
  const { data, error } = await platformApi.GET('/api/v1/conversations/{id}/state', {
    params: { path: { id: conversationId } }
  });
  if (error) throw error;
  return ((data as { state?: Record<string, unknown> } | undefined)?.state ?? {}) as Record<string, unknown>;
}
