'use client';

// Real backend calls via the typed client. Endpoints: (`GET .../subagents`,
// `GET .../subagent-candidates`, `PUT/DELETE .../subagents/{childAgentId}`).

import { platformApi } from '@/lib/platform-api/typed-client';
import type { AgentSummary, SubagentEdgeMode, SubagentEdgeView } from '@/types/platform';

export async function getSubagents(envId: string, agentId: string): Promise<SubagentEdgeView[]> {
  const { data, error } = await platformApi.GET('/api/v1/environments/{envId}/agents/{agentId}/subagents', {
    params: { path: { envId, agentId } }
  });
  if (error) throw error;
  return (data ?? []) as SubagentEdgeView[];
}

/** Agents in the same environment that aren't already a child (and aren't this agent) — addable as a subagent. */
export async function getSubagentCandidates(envId: string, agentId: string): Promise<AgentSummary[]> {
  const { data, error } = await platformApi.GET('/api/v1/environments/{envId}/agents/{agentId}/subagent-candidates', {
    params: { path: { envId, agentId } }
  });
  if (error) throw error;
  return (data ?? []) as AgentSummary[];
}

export interface SubagentEdgeFlags {
  canDelegate: boolean;
  canReadOutput: boolean;
  isVisible: boolean;
  /**
   * Natural-language: when the parent should delegate to this child — surfaced to the LLM in the
   * delegation tool's description (see backend's `DelegatingSubagentTool`). An empty string is
   * treated identically to unset (the backend blank-checks before using it), so this is kept as a
   * plain `string` rather than `string | null` — one less null/empty distinction for the form to
   * carry around.
   */
  entryCondition: string;
  /** Natural-language: when the child's delegated task is considered complete — folded into the
   * task text the child receives. Same empty-string-means-unset treatment as `entryCondition`. */
  exitCondition: string;
  /**
   * `DELEGATE` (tool call returning output) or `TRANSFER` (the child takes over the conversation until
   * it calls `return_to_caller`). Omitted keeps the edge's current mode (docs/agent-routing.md).
   */
  mode?: SubagentEdgeMode;
}

/**
 * `PUT .../subagents/{childAgentId}` body — hand-written mirror of the Java
 * `SubagentController.SubagentEdgeRequest` record until the OpenAPI snapshot is regenerated (it
 * predates `mode`). A value of this wider type is accepted by the typed client without a cast.
 */
export interface SubagentEdgeRequest {
  canDelegate: boolean;
  canReadOutput: boolean;
  isVisible: boolean;
  entryCondition?: string;
  exitCondition?: string;
  mode?: SubagentEdgeMode;
}

export async function upsertSubagent(
  envId: string,
  agentId: string,
  childAgentId: string,
  flags: SubagentEdgeFlags
): Promise<SubagentEdgeView> {
  const body: SubagentEdgeRequest = flags;
  const { data, error } = await platformApi.PUT('/api/v1/environments/{envId}/agents/{agentId}/subagents/{childAgentId}', {
    params: { path: { envId, agentId, childAgentId } },
    body
  });
  if (error) throw error;
  return data as SubagentEdgeView;
}

export async function removeSubagent(envId: string, agentId: string, childAgentId: string): Promise<void> {
  const { error } = await platformApi.DELETE('/api/v1/environments/{envId}/agents/{agentId}/subagents/{childAgentId}', {
    params: { path: { envId, agentId, childAgentId } }
  });
  if (error) throw error;
}
