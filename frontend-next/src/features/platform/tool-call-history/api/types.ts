// Hand-authored — `GET /api/v1/environments/{envId}/tool-call-history` is a brand-new endpoint,
// not in the checked-in OpenAPI snapshot yet (see `./service.ts`'s header comment).

/**
 * One direct tool invocation, as traced by `platform-langchain4j`'s tool executor. `arguments`/
 * `result` are genuinely arbitrary JSON on the real backend (verified against a live response) —
 * each can be a nested object, a bare string/number/boolean leaf, an empty object `{}`, or `null`
 * (e.g. a tool that returns nothing). Never assume either is a `Record<string, unknown>`.
 */
export interface ToolCallHistoryEntry {
  traceId: string;
  conversationId: string;
  agentId: string;
  agentSlug: string;
  agentName: string;
  toolName: string;
  arguments: unknown;
  result: unknown;
  success: boolean;
  latencyMs: number;
  /** ISO-8601 instant. */
  startedAt: string;
}

/** All optional — mirrors the backend's query params exactly, same names. */
export interface ToolCallHistoryFilters {
  agentId?: string;
  /** Exact match against a tool's slug, server-side — no partial/fuzzy matching. */
  toolName?: string;
  success?: boolean;
  /** ISO-8601 instant. */
  from?: string;
  /** ISO-8601 instant. */
  to?: string;
  /** Server default 200, hard cap 1000. */
  limit?: number;
}
