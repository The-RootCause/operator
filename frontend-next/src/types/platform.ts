// Domain types for the platform's backend, layered over the generated OpenAPI types
// (`./generated/platform-api.d.ts`, produced from `../../openapi/platform.json` by `bun run api:sync`).
//
// Every DTO the spec describes is an alias of its generated schema. springdoc emits neither
// `required` nor `nullable`, so the raw schemas are all-optional and never-null; the helpers below
// make fields non-optional (the backend always serialises them) and re-add `| null` where the
// backend really sends `null`. Fields are narrowed further only where the spec is too loose:
//   - a bare `string` where the backend only ever sends a small enum (narrowed to a union),
//   - an opaque `JsonNode` / `object` (a free-form JSON column or a `Map`) — typed from the Java
//     source or this app's own editors,
//   - endpoints whose response springdoc can only describe as `object` (the sealed change-proposal
//     and merge-outcome results, `POST .../test-connection`), which stay fully hand-written.
// Each remaining hand-written type says why in its comment.

import type { components } from './generated/platform-api';

type Schemas = components['schemas'];

/** Every property of a generated (all-optional) schema made non-optional. */
type Full<T> = { [K in keyof T]-?: T[K] };

/**
 * A generated schema as the backend actually sends it: every field present, the `N` fields
 * nullable, and the `O` fields optional and nullable (absent from older backends / rows).
 */
type Dto<T, N extends keyof T = never, O extends keyof T = never> = Full<Omit<T, N | O>> & {
  [K in N]-?: Exclude<T[K], undefined> | null;
} & { [K in O]?: Exclude<T[K], undefined> | null };

/**
 * Drops the empty `Record<string, never>` base springdoc gives every subtype of a Java sealed
 * interface (`TimelineEvent & {...}`), leaving the subtype's own fields.
 */
type Own<T> = { [K in keyof T as string extends K ? never : K]: T[K] };

// ---- Organizations / projects / environments ---------------------------------

export type Organization = Dto<Schemas['OrganizationSummary'], 'domain'>;

/** `POST /api/v1/orgs/auto-join` — `organization` is only set when `joined` is `true`. */
export type AutoJoinResult = Full<Omit<Schemas['AutoJoinResponse'], 'organization'>> & {
  organization: Organization | null;
};

export type Project = Dto<
  Schemas['ProjectSummary'],
  never,
  | 'githubRepoOwner'
  | 'githubRepoName'
  | 'githubInstallationId'
  | 'gitRepoBaseUrl'
  | 'gitHostBaseUrl'
>;

/** `POST /api/v1/projects/{projectId}/git-webhook` — always 200; `registered: false` + `message` on refusal. */
export type GitWebhookRegistrationResult = Full<Schemas['GitWebhookRegistrationResult']>;

/** `writeMode` is a bare string in the spec. */
export type Environment = Dto<
  Omit<Schemas['EnvironmentSummary'], 'writeMode'>,
  'mainAgentId' | 'forkedFromEnvironmentId'
> & {
  writeMode: 'DIRECT' | 'PULL_REQUEST';
};

export type SyncStatus = NonNullable<Schemas['Agent']['syncStatus']>;

export type EnvironmentSyncSummary = Full<Schemas['EnvironmentSyncSummary']>;

// ---- Agents -------------------------------------------------------------------

/** `spec`/`runtime` are opaque `JsonNode`s in the spec. */
export type Agent = Dto<
  Omit<Schemas['Agent'], 'spec' | 'runtime' | 'sharedInstructionsText' | 'guardrailsText'>,
  never,
  'description' | 'parentAgentId' | 'pendingPrUrl'
> & {
  spec?: Record<string, unknown>;
  /** Prompt layers inherited by every agent below this one on the delegate/transfer chain. */
  sharedInstructionsText?: string | null;
  guardrailsText?: string | null;
  /** The validated `runtime:` block (`AgentRuntimeOptions`), canonical form; `null` when unset. */
  runtime?: AgentRuntimeOptions | null;
};

// HAND-WRITTEN: `Agent.runtime` is a free-form `JsonNode` in the spec; the shapes below mirror the
// backend's `AgentRuntimeOptions` validation.

/**
 * An agent's `runtime` options. Every key is optional; absent = the platform default. Extensible:
 * the editor preserves keys it doesn't know about when saving.
 */
export interface AgentRuntimeOptions {
  inheritSharedInstructions?: boolean;
  inheritGuardrails?: boolean;
  directTool?: DirectToolOptions;
  /**
   * Skills the agent can activate: a plain list, or `{ items, scopeTools }` (the backend
   * canonicalizes to the plain list when `scopeTools` is off). An item is a library skill slug or
   * an inline skill.
   */
  skills?: RuntimeSkillItem[] | { items: RuntimeSkillItem[]; scopeTools?: boolean };
  /** Reply checks run on the final reply of each turn (`runtime.guardrails`); absent = off. */
  guardrails?: ReplyGuardrailOptions;
  retrieval?: AgentRetrievalOptions;
  routing?: AgentRoutingOptions;
  [key: string]: unknown;
}

/** `runtime.routing`: per-agent routing behaviour. */
export interface AgentRoutingOptions {
  /**
   * Reply used when routing hits the hop limit and no agent produced any text (non-blank, at most
   * 2000 characters); absent = the platform default.
   */
  hopCapFallbackMessage?: string;
  [key: string]: unknown;
}

/**
 * `runtime.retrieval`: per-agent knowledge-base retrieval overrides. Precedence: agent knowledge-base
 * grant override > agent runtime > knowledge base. Every key optional; absent = inherit.
 */
export interface AgentRetrievalOptions {
  /** Rewrite follow-up questions into standalone search queries before retrieving. */
  queryTransform?: {
    enabled: boolean;
    /** chat model config uuid; omitted = the project's utility model */
    modelConfig?: string;
    /** 1..20, default 3 */
    historyTurns?: number;
  };
  /** 0..1 */
  minRelevance?: number;
  /** 0..1 */
  weakHitThreshold?: number;
  /** chat model config uuid */
  llmRerankModelConfigId?: string;
  [key: string]: unknown;
}

/** An inline `runtime.skills` item (a skill that isn't in the environment's library). */
export interface InlineRuntimeSkill {
  name: string;
  description: string;
  content: string;
  [key: string]: unknown;
}

/** A `runtime.skills` item: a library skill's slug, or an inline skill. */
export type RuntimeSkillItem = string | InlineRuntimeSkill;

/**
 * `runtime.guardrails` (backend reply guardrails), canonical form: false/empty values omitted,
 * `languageMatch`/`grounding` are `true` or an options object, `reprompt` omitted when default
 * (`maxAttempts` 1, no instruction). Patterns are regexes matched case-insensitively.
 */
export interface ReplyGuardrailOptions {
  /** 1..50 */
  maxSentences?: number;
  languageMatch?: true | { stateKey: string };
  toolNarration?: true;
  forbiddenPatterns?: string[];
  requiredPatterns?: string[];
  /** `pattern` must not appear before `notBefore`. */
  ordering?: ReplyOrderingRule[];
  grounding?: true | { modelConfigId: string };
  /** `maxAttempts` 0..2 (0 = observe only); `instruction` ≤ 2000 chars, may use `{{language}}`. */
  reprompt?: { maxAttempts?: number; instruction?: string };
}

export interface ReplyOrderingRule {
  pattern: string;
  notBefore: string;
}

/** `runtime.directTool`: one scripted tool call with templated arguments, then a templated reply. */
export interface DirectToolOptions {
  tool: string;
  /** string leaves are `{{...}}` templates over input.message / input.reason / state / vars */
  arguments?: Record<string, unknown>;
  message: string | DirectToolMessageSwitch;
}

export interface DirectToolMessageSwitch {
  select: string;
  cases: Record<string, string>;
  default: string;
}

/** How a parent reaches a child agent: as a tool call returning output, or by handing over the conversation. */
export type SubagentEdgeMode = 'DELEGATE' | 'TRANSFER';

// ---- Tools --------------------------------------------------------------------

export type ToolKind = NonNullable<Schemas['Tool']['kind']>;

/** `jsonSchema`/`implementationBinding`/`paramBindings` are opaque `JsonNode`s in the spec. */
export type Tool = Dto<
  Omit<Schemas['Tool'], 'jsonSchema' | 'implementationBinding' | 'paramBindings'>,
  'triggerGuidance'
> & {
  jsonSchema: Record<string, unknown>;
  implementationBinding?: Record<string, unknown>;
  /** Keyed by JSON-Schema property name. Missing entry for a property means `AGENT` (the LLM fills it in). */
  paramBindings: Record<string, ToolParamBinding> | null;
};

/**
 * HAND-WRITTEN (`paramBindings` is a `JsonNode` in the spec): the tool DEFINITION's own default
 * parameter bindings. A sibling of (not the same type as) `ToolGrantParamBinding`, the per-agent
 * grant OVERRIDE layered on top — same sources minus the grant-only `CALLER`. `STATE` needs
 * `stateKey` + optional `fallback`; `GLOBAL`/`SECRET` need `varKey` (an `environment_variables.key`;
 * `SECRET` implies `isSecret`).
 */
export type ToolParamBinding = {
  source: 'AGENT' | 'STATE' | 'GLOBAL' | 'SECRET' | 'SYSTEM';
  /** `STATE` only. */
  stateKey?: string;
  /** `STATE` or `SYSTEM` — a literal fallback value used when the key resolves to nothing at runtime. */
  fallback?: unknown;
  /** `GLOBAL` or `SECRET` only. */
  varKey?: string;
  /** `SYSTEM` only — a read-only `system.*` name (e.g. `vf_now`), computed fresh for every call. */
  key?: string;
};

// ---- Tool `implementationBinding` shapes (kind-specific) -------------------
//
// HAND-WRITTEN: `Tool.implementationBinding` is an opaque `JsonNode` (a free-form JSONB column), so
// these are this app's own types for the two kinds the editor builds structured UI for (HTTP,
// JAVASCRIPT). Any other kind's binding is passed through unchanged.

export type HttpMethod = 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';

/** `HttpImplementationBinding.bodyType` — defaults to `'JSON'` when absent. */
export type HttpBodyType = 'JSON' | 'FORM_URLENCODED' | 'RAW' | 'NONE';

export interface HttpImplementationBinding {
  method: HttpMethod;
  /** Supports `{{input.x}}` / `{{state.x}}` / `{{vars.x}}` templating, resolved server-side. */
  url: string;
  headers?: Record<string, string>;
  /** Defaults to `'JSON'` server-side when absent. */
  bodyType?: HttpBodyType;
  /** Only meaningful when `bodyType === 'RAW'` — sets the request's default `Content-Type` header (falls back to `text/plain` server-side if unset). */
  bodyContentType?: string;
  /**
   * Shape depends on `bodyType`: `JSON` — templated string or a plain object; `FORM_URLENCODED` —
   * `Record<string,string>` of field name → templated value; `RAW` — a plain template string;
   * `NONE` — omitted entirely. Supports the same `{{...}}` templating as `url` throughout.
   */
  body?: string | Record<string, string>;
  /**
   * Extracts values out of a successful call's (JSON) response body straight into conversation
   * state. `responsePath` is a bare, null-safe `a.b[0].c`-style path against the parsed response
   * body (no `{{}}` wrapper — extraction, not templating). A missing path, a non-JSON response, or
   * an out-of-bounds index resolve to "no value"; then `fallback` (if given) is written instead;
   * with neither, that mapping is skipped. See `HttpToolExecutor`'s javadoc (backend).
   */
  responseMapping?: ToolResponseMapping[];
}

export interface ToolResponseMapping {
  responsePath: string;
  stateKey: string;
  /** Raw JSON value (string/number/boolean/null) — used only when `responsePath` resolves to nothing. */
  fallback?: unknown;
}

export interface JavascriptImplementationBinding {
  /** Supports the same templating as `HttpImplementationBinding.url`. */
  code: string;
}

// ---- Tool test-run (`POST /api/v1/tools/test-run`) ------------------------------

/** `ConsoleEntry.level` is a bare string in the spec. */
export type ToolConsoleLogLevel = 'log' | 'warn' | 'error';

export type ToolConsoleLogEntry = Full<Omit<Schemas['ConsoleEntry'], 'level'>> & {
  level: ToolConsoleLogLevel;
};

/**
 * HAND-WRITTEN over `TestRunRequest`: its `jsonSchema`/`implementationBinding`/`paramBindings`/
 * `input` are opaque `JsonNode`s.
 */
export type ToolTestRunRequest = Pick<
  Schemas['TestRunRequest'],
  'environmentId' | 'conversationId'
> & {
  kind: ToolKind;
  jsonSchema: Record<string, unknown>;
  implementationBinding?: Record<string, unknown>;
  /** The draft tool's own default bindings, resolved/redacted server-side like a real call (minus any grant). */
  paramBindings?: Record<string, ToolParamBinding>;
  /** Model-provided call args for this test run, keyed by the tool's own `jsonSchema` properties. */
  input: Record<string, unknown>;
};

/** `output` is an opaque `object` in the spec; `error` is only set on failure. */
export type ToolTestRunResult = Full<
  Omit<Schemas['TestRunResult'], 'output' | 'consoleLogs' | 'error'>
> &
  Pick<Schemas['TestRunResult'], 'error'> & {
    output: unknown;
    consoleLogs: ToolConsoleLogEntry[];
  };

// ---- Environment variables ('vars') and state variables ------------------------

/**
 * `value` is `null` when `isSecret` and the backend withholds it; `needsValue` = a secret declared
 * without a value. `type`/`description` are the `variables.yaml` declaration (docs/environment-declarations.md);
 * `pendingPrUrl` is set when a write to a protected environment was proposed as a pull request.
 */
export type EnvironmentVariable = Dto<
  Omit<Schemas['EnvironmentVariableSummary'], 'needsValue'>,
  'value',
  'type' | 'description' | 'pendingPrUrl' | 'createdAt' | 'updatedAt'
> &
  Pick<Schemas['EnvironmentVariableSummary'], 'needsValue'>;

/** `defaultValue` is an opaque `JsonNode` in the spec; `pendingPrUrl` as on {@link EnvironmentVariable}. */
export type StateVariableSummary = Dto<
  Omit<Schemas['StateVariableSummary'], 'defaultValue'>,
  'description',
  'pendingPrUrl'
> & {
  defaultValue: unknown;
};

/**
 * HAND-WRITTEN (`StateShapeSuggestion.shape` is a `JsonNode`): observed JSON shape of a value. For
 * an object's `properties`, a child's presence ratio is `child.seen / parent.seen`; `items.seen`
 * counts sampled array elements.
 */
export interface ShapeNode {
  type: string;
  seen: number;
  properties?: Record<string, ShapeNode>;
  items?: ShapeNode;
}

/** HAND-WRITTEN: `StateShapeSuggestion.sources` entries are bare strings in the spec. */
export type StateSuggestionSource = 'start' | 'voiceflow' | 'transcript' | 'patch';

/** `GET .../state-variables/suggestions`. `suggestedType` is a bare string and `shape`/`examples` `JsonNode`s in the spec. */
export type StateShapeSuggestion = Dto<
  Omit<Schemas['StateShapeSuggestion'], 'suggestedType' | 'shape' | 'examples'>,
  'declaredType'
> & {
  /** What Declare would use; `null` when ambiguous (the admin must pick a type). */
  suggestedType: 'STRING' | 'NUMBER' | 'BOOLEAN' | 'OBJECT' | 'ARRAY' | null;
  shape: ShapeNode | null;
  /** Up to 3 redacted/truncated example values; `[]` when redacted. */
  examples: unknown[];
};

// ---- Traffic splits (`envId` in the path is always the SOURCE environment) -----

export type TrafficSplitSummary = Full<Schemas['TrafficSplitSummary']>;

/** Body for both create and update (`PUT` requires the FULL object). */
export type TrafficSplitInput = Full<Schemas['CreateTrafficSplitRequest']>;

// ---- LLM provider / model configuration -----------------------------------

export type ProviderCatalogEntry = Full<Schemas['ProviderCatalogEntry']>;

/** HAND-WRITTEN: `ModelConfig.params` is an opaque `JsonNode` in the spec. */
export interface LlmModelConfigParams {
  temperature?: number;
  maxTokens?: number;
  baseUrl?: string;
  [key: string]: unknown;
}

/** `projectId` is null for a config not scoped to one project; `params` is an opaque `JsonNode` in the spec. */
export type LlmModelConfig = Dto<
  Omit<Schemas['ModelConfig'], 'params'>,
  'projectId' | 'apiKeyId' | 'fallbackModelConfigId'
> & {
  params: LlmModelConfigParams | null;
};

/**
 * HAND-WRITTEN: `POST /api/v1/model-configs/test-connection` is an opaque `object` in the spec (a
 * `Map<String,Object>`). Always 200; success/failure lives in the body.
 */
export interface ModelTestResult {
  success: boolean;
  message: string;
  latencyMs: number | null;
}

// ---- Conversations ----------------------------------------------------------

// HAND-WRITTEN: no schema — the playground's own transcript-rendering shape.
export type ConversationRole = 'user' | 'assistant' | 'tool';

export interface ConversationMessage {
  id: string;
  role: ConversationRole;
  content: string;
  toolCalls?: unknown[];
}

// ---- Audit log --------------------------------------------------------------

/** `AuditLogEntry.actorType` is a bare string in the spec. */
export type AuditActorType = 'USER' | 'GITHUB' | 'SYSTEM' | 'AGENT';

/**
 * `before`/`after` are opaque objects in the spec. `actorEmail` is only set for USER rows;
 * `projectId`/`environmentId` are null for org-level events; `actorLabel`/`entityLabel` are
 * read-time labels, null when the row is gone.
 */
export type AuditLogEntry = Dto<
  Omit<Schemas['AuditLogEntry'], 'actorType' | 'before' | 'after'>,
  'entityId' | 'gitCommitSha' | 'correlationId',
  'actorEmail' | 'projectId' | 'environmentId' | 'actorLabel' | 'entityLabel'
> & {
  actorType: AuditActorType;
  before: unknown;
  after: unknown;
};

// ---- API keys ---------------------------------------------------------------

/** `ApiKeySummary.scope` is a bare string in the spec. */
export type ApiKeyScope = 'PLATFORM' | 'PROVIDER';

export type ApiKeySummary = Dto<
  Omit<Schemas['ApiKeySummary'], 'scope'>,
  'provider' | 'lastUsedAt' | 'revokedAt'
> & {
  scope: ApiKeyScope;
};

/**
 * Project-scoped runtime API key (`GET/POST /projects/{projectId}/runtime-api-keys`), sent as
 * `Authorization: <key>` to the Voiceflow-compatible runtime. `keyPrefix` is the first 12 chars;
 * `revokedAt` is null while active; `lastUsedAt` is null = never used (accurate to the minute).
 */
export type RuntimeApiKeySummary = Dto<Schemas['RuntimeApiKeySummary'], 'revokedAt' | 'lastUsedAt'>;

/** The only response that ever carries the plaintext secret. */
export type IssuedRuntimeApiKey = Full<Omit<Schemas['CreateRuntimeApiKeyResponse'], 'summary'>> & {
  summary: RuntimeApiKeySummary;
};

// ---- Subagent hierarchy and tool grants -------------------------------------

/** `mode` is a bare string in the spec; older backends omit it (= `DELEGATE`). */
export type SubagentEdgeView = Full<Omit<Schemas['SubagentEdgeView'], 'mode'>> & {
  mode?: SubagentEdgeMode;
};

/** Minimal agent shape used when listing subagent-candidates (agents addable as a child). */
export type AgentSummary = Full<Schemas['AgentSummary']>;

/**
 * HAND-WRITTEN (`ToolSummary.paramBindings` is a `JsonNode`): a per-agent tool-grant parameter
 * binding, verified against `backend/platform-langchain4j/.../ParamBindingToolExecutor`. `STATE`
 * uses `stateKey` (+ optional `fallback`: bound state value → `fallback` → the LLM's own argument),
 * `GLOBAL`/`SECRET` both use `varKey` (same `environment_variables` lookup — `SECRET` is only a
 * label), `CALLER` keeps the plain `key` (`"message"` or `"task"`), `SYSTEM` uses `key` for a
 * `system.*` name. `AGENT` (or no binding) is a no-op — the LLM's own value wins. If a contract
 * claim disagrees with this, re-verify against that Java source.
 */
export type ToolGrantParamBinding = {
  source: 'AGENT' | 'STATE' | 'GLOBAL' | 'SECRET' | 'CALLER' | 'SYSTEM';
  /** `STATE` only. */
  stateKey?: string | null;
  /** `STATE` or `SYSTEM` — a literal fallback value used when the key resolves to nothing at runtime. */
  fallback?: unknown;
  /** `GLOBAL` or `SECRET` only. */
  varKey?: string | null;
  /** `CALLER` — `"message"` (direct chat) or `"task"` (delegation); `SYSTEM` — a `system.*` name (e.g. `vf_now`). */
  key?: string | null;
};

/** HAND-WRITTEN (`ToolSummary.jsonSchema` is a `JsonNode`): only as far as the grant UI navigates it. */
export interface ToolGrantJsonSchema {
  properties?: Record<string, { type?: string; description?: string }>;
  required?: string[];
}

/**
 * A tool granted (or grantable) to a single agent (`agent_tool_grants`, plain Postgres CRUD).
 * `descriptionOverride` null = use the tool's own description; `paramBindings` is `{}` when unset.
 */
export type ToolGrantSummary = Dto<
  Omit<Schemas['ToolSummary'], 'jsonSchema' | 'paramBindings'>,
  'descriptionOverride'
> & {
  jsonSchema: ToolGrantJsonSchema;
  paramBindings: Record<string, ToolGrantParamBinding>;
};

/** `PUT .../tool-grants` request entry (full replace). `constraints` is a `JsonNode` in the spec. */
export type ToolGrantWriteRequest = Full<Omit<Schemas['ToolGrantRequest'], 'constraints'>> & {
  constraints: {
    descriptionOverride?: string | null;
    paramBindings?: Record<string, ToolGrantParamBinding>;
  } | null;
};

// ---- SSO / identity federation -------------------------------------------

export type SsoProviderId = 'saml' | 'oidc';

export type SsoConfigSummary = Dto<Schemas['SsoConfigSummary'], 'alias' | 'ssoMode'>;

// ---- Error bodies -----------------------------------------------------------
// HAND-WRITTEN: error responses are not described in the spec.

/** Shape returned by the API when a save's baseCommitSha no longer matches the entity's current sha. */
export interface StaleBaseError {
  errorCode: 'STALE_BASE';
  currentHeadSha: string;
  yourBaseSha: string;
}

export interface ApiErrorShape {
  errorCode: string;
  message?: string;
  [key: string]: unknown;
}

// ---- Knowledge bases -------------------------------------------------------
//
// `sourceBlobSha` is the git blob sha of the KB's `kb.yaml` — distinct from `sourceCommitSha` (the
// commit that last touched it). It is what the optimistic-concurrency check on `PUT .../changes`
// compares against: always send `kb.sourceBlobSha` as `baseCommitSha`, never `sourceCommitSha`.
// `embeddingDimension` is null until the first successful reindex.

export type KnowledgeBaseSummary = Dto<
  Omit<Schemas['KnowledgeBaseSummary'], 'syncStatus'>,
  'embeddingModelConfigId' | 'lastRefreshedAt' | 'sourceBlobSha' | 'embeddingDimension'
> & {
  syncStatus: SyncStatus;
};

/** Matches the backend enum `com.platform.domain.KbSourceType` (a bare string in the spec). */
export type KbSourceType = 'GIT_FILE' | 'URL' | 'UPLOADED_OBJECT';

/** `displayName`: the name to show (an upload's uploaded name); absent from older backends. */
export type KbSourceView = Dto<Omit<Schemas['KbSourceView'], 'sourceType'>, never, 'displayName'> & {
  sourceType: KbSourceType;
};

/** `chunkingConfig` is an opaque `JsonNode` in the spec. */
export type KnowledgeBaseDetail = Dto<
  Omit<Schemas['KnowledgeBaseDetail'], 'syncStatus' | 'chunkingConfig' | 'sources'>,
  | 'embeddingModelConfigId'
  | 'lastRefreshedAt'
  | 'sourceCommitSha'
  | 'sourceBlobSha'
  | 'embeddingDimension'
> & {
  syncStatus: SyncStatus;
  chunkingConfig: unknown;
  sources: KbSourceView[];
};

/** Synchronous `POST .../reindex` result; `status` is a bare string in the spec. */
export type ReindexResult = Dto<
  Omit<Schemas['KnowledgeBaseReindexResult'], 'status'>,
  'lastRefreshedAt'
> & {
  status: 'completed' | 'skipped';
};

/**
 * HAND-WRITTEN (the change-proposal result is an opaque `object` in the spec): success body of
 * `POST .../knowledge-bases` and `PUT .../knowledge-bases/{kbId}/changes`, same shape as
 * `tools/api/service.ts`'s `ToolChangeResult`. A save that changes `embeddingModelConfigId`/
 * `chunkingConfig` reindexes synchronously, but the outcome is not on this response — callers rely
 * on the detail-query invalidation to pick up `syncStatus`/`lastRefreshedAt`/`embeddingDimension`.
 */
export interface KnowledgeBaseChangeResult {
  syncStatus: SyncStatus;
  sourceCommitSha?: string;
  sourceBlobSha?: string;
  pendingPrUrl?: string;
  prNumber?: number;
  branchName?: string;
  /** Only present on create (`POST .../knowledge-bases`). */
  id?: string;
}

/** One entry of `POST .../sources/batch` — each URL is validated/reported independently. */
export type KbSourceBatchItemResult = Dto<Omit<Schemas['BatchItemResult'], 'source'>, 'error'> & {
  source: KbSourceView | null;
};

export type KbSourceBatchResult = Full<Omit<Schemas['BatchUrlSourceResponse'], 'results'>> & {
  results: KbSourceBatchItemResult[];
};

/**
 * A chunk from `POST /api/v1/knowledge-bases/{kbId}/test-query`. `score` can be null (not every
 * retriever attaches one). Only the fields this UI reads are picked.
 */
export type KbTestQueryMatch = Dto<
  Pick<Schemas['TestQueryMatch'], 'text' | 'score' | 'sourceId' | 'sourceUri'>,
  'score' | 'sourceId' | 'sourceUri'
>;

export type KbTestQueryResult = Full<Pick<Schemas['TestQueryResult'], 'query' | 'maxResults'>> & {
  matches: KbTestQueryMatch[];
};

/**
 * `POST /api/v1/environments/{envId}/knowledge-bases/test-query` — queries every published KB with
 * an embedding model. KBs embedded with different models are incomparable, so `byKnowledgeBase` is
 * always populated (a failing KB carries its own `error`) and `combinedRanking` only when
 * `scoresComparableAcrossKnowledgeBases`.
 */
export type EnvKbTestQueryMatch = Dto<
  Schemas['EnvironmentQueryMatch'],
  'score' | 'sourceId' | 'sourceUri',
  'rerankScore' | 'relevance' | 'retrievalSource' | 'rrfScore'
>;

export type EnvKbTestQueryGroup = Dto<
  Omit<Schemas['KnowledgeBaseQueryGroup'], 'matches'>,
  'embeddingModelConfigId' | 'error',
  'rerankerId' | 'llmRerankModelConfigId' | 'weakHit'
> & {
  matches: EnvKbTestQueryMatch[];
};

export type EnvKbTestQueryResult = Full<
  Omit<Schemas['EnvironmentTestQueryResult'], 'combinedRanking' | 'byKnowledgeBase'>
> & {
  combinedRanking: EnvKbTestQueryMatch[];
  byKnowledgeBase: EnvKbTestQueryGroup[];
};

// ---- Environment merge -----------------------------------------------------

export type MergePreviewResult = Full<Schemas['MergePreviewResult']>;

// HAND-WRITTEN: `POST .../merge`'s response is an opaque `object` in the spec (the sealed
// `MergeOutcome` interface), and the 409 conflict body is an error response.

export interface MergeSuccessResult {
  outcome: 'MERGED';
  mergeCommitSha: string;
}

export interface MergePullRequestResult {
  outcome: 'PULL_REQUEST';
  prNumber: number;
  prUrl: string;
}

/** The 200/202 success shapes for `POST /environments/{envId}/merge`; a conflict is a thrown `ApiError` (409, see `isMergeConflictError`). */
export type MergeExecutionResult = MergeSuccessResult | MergePullRequestResult;

/** Body of the 409 `ApiError` thrown for a real merge conflict — see `isMergeConflictError`. */
export interface MergeConflictErrorShape extends ApiErrorShape {
  errorCode: 'MERGE_CONFLICT';
  conflictingFiles: string[];
}

/** `ConflictSummary.kind` is a bare string in the spec. */
export type ConflictKind = 'STALE_BASE' | 'GIT_MERGE_CONFLICT' | 'SEMANTIC_CONFLICT';

export type ConflictSummary = Full<Omit<Schemas['ConflictSummary'], 'kind'>> & {
  kind: ConflictKind;
};

// ---- Conversation transcript viewer + x-ray graph --------------------------

/**
 * `currentState` is optional (older backends omit it; `conversation-state.ts` reads
 * `currentState ?? status`); `metadata` (`conversations.metadata`, a `JsonNode` in the spec) is a
 * flat string map. `toolsUsed`/`delegatedAgentSlugs` are sorted, never null.
 */
export type ConversationSummary = Dto<
  Omit<Schemas['ConversationSummary'], 'currentState' | 'metadata'>,
  'agentSlug' | 'agentName' | 'lastMessagePreview'
> &
  Pick<Schemas['ConversationSummary'], 'currentState'> & {
    metadata?: Record<string, string> | null;
  };

// HAND-WRITTEN: `conversation_messages.metadata` is a `JsonNode` in the spec.

/** A file on a transcript message (`conversation_messages.metadata.attachments[]`). */
export interface MessageAttachment {
  url: string;
  filename?: string | null;
  mimeType?: string | null;
  size?: number | null;
}

/** `conversation_messages.metadata`: attachments, and for role `human_agent` the human agent. */
export interface MessageMetadata {
  attachments?: MessageAttachment[] | null;
  humanAgent?: { id?: string | null; name?: string | null; avatarUrl?: string | null } | null;
  handoff?: { id?: string; relayed?: boolean } | null;
  /** `'function'` = an assistant row produced by a function (a `conversation.started` opening message). */
  source?: string | null;
  /** With `source === 'function'`: the function and the run that produced the row. */
  function?: { slug?: string | null; runId?: string | null } | null;
  [key: string]: unknown;
}

/**
 * HAND-WRITTEN mixin: the agent that handled a reply / step. Optional + nullable — user rows and rows
 * recorded before agent attribution existed have none (fall back to the conversation's root agent).
 */
export interface AgentAttribution {
  agentId?: string | null;
  agentSlug?: string | null;
  agentName?: string | null;
}

/** `{id, slug, name}` of an agent, as the routing endpoints and SSE events carry it. */
export type AgentRef = Dto<Schemas['AgentRef'], 'id' | 'slug' | 'name'>;

// `GET .../conversations/{id}/timeline` events. springdoc can't see through the Java `sealed
// interface TimelineEvent`: each subtype is `TimelineEvent & {...}` with `type` a bare string, so
// each is narrowed to a literal `type` here to make `TimelineEvent` a real discriminated union.

type AttributionKeys = 'agentId' | 'agentSlug' | 'agentName';

export type MessageTimelineEvent = Dto<
  Omit<Own<Schemas['MessageEvent']>, 'type' | 'metadata' | AttributionKeys>,
  'content'
> &
  AgentAttribution & {
    type: 'message';
    /** `user` | `assistant` | `human_agent` (human handoff) | `handoff` (handoff service notice). */
    role: string;
    metadata?: MessageMetadata | null;
  };

export type ToolCallTimelineEvent = Dto<
  Omit<Own<Schemas['ToolCallEvent']>, 'type' | 'arguments' | 'result' | AttributionKeys>,
  'parentTraceId' | 'toolName' | 'latencyMs' | 'error'
> &
  AgentAttribution & {
    type: 'tool_call';
    arguments: unknown;
    result: unknown;
  };

/** HAND-WRITTEN: `KbRetrievalEvent.sources` is a `JsonNode` in the spec. */
export interface KbRetrievalSource {
  text?: string;
  metadata?: Record<string, unknown>;
  /** Vector similarity (LangChain4j `ContentMetadata.SCORE`); null/absent on older traces. */
  score?: number | null;
  /** Re-ranker score when a reranker is attached; null when not re-ranked. */
  rerankScore?: number | null;
  /**
   * Normalised 0..1 relevance (docs/retrieval.md): the re-rank relevance when re-ranked, else the
   * pre-fusion relevance (vector = cosine, keyword = normalised full-text rank). Absent on older traces.
   */
  relevance?: number | null;
  /** `vector` | `keyword` | `vector+keyword` (hybrid retrieval). */
  retrievalSource?: string | null;
  /** Reciprocal Rank Fusion score (hybrid only). */
  rrfScore?: number | null;
}

/** `weakHit`: best normalised relevance below 0.5 (or nothing retrieved); null/absent on older traces. */
export type KbRetrievalTimelineEvent = Dto<
  Omit<Own<Schemas['KbRetrievalEvent']>, 'type' | 'sources' | AttributionKeys>,
  'parentTraceId',
  'weakHit'
> &
  AgentAttribution & {
    type: 'kb_retrieval';
    sources: KbRetrievalSource[] | null;
  };

/**
 * `beforeValue` is always `null` today — `conversation_state` stores only the current value per key,
 * so this is "key X's last-known value at time T", not a true diff.
 */
export type StateUpdateTimelineEvent = Full<
  Pick<Own<Schemas['StateUpdateEvent']>, 'timestamp' | 'variableName'>
> & {
  type: 'state_update';
  beforeValue: unknown;
  afterValue: unknown;
};

export type AgentInvocationStartTimelineEvent = Dto<
  Omit<Own<Schemas['AgentInvocationStartEvent']>, 'type' | 'input'>,
  'parentTraceId' | AttributionKeys
> & {
  type: 'agent_invocation_start';
  input: unknown;
};

export type AgentInvocationEndTimelineEvent = Dto<
  Omit<Own<Schemas['AgentInvocationEndEvent']>, 'type' | 'output'>,
  'parentTraceId' | AttributionKeys | 'latencyMs' | 'error'
> & {
  type: 'agent_invocation_end';
  output: unknown;
};

/**
 * Agent routing (`AGENT_TRANSFER` / `AGENT_RETURN` trace rows): a `transfer_to_<slug>` hop or a
 * `return_to_caller` / one-shot pop / reset. `capped` = the per-turn hop cap stopped a transfer;
 * `oneShot` = a direct-tool agent popped itself; `reset` = `POST /conversations/{id}/active-agent/reset`.
 */
export type AgentRoutingTimelineEvent = Dto<
  Omit<Own<Schemas['AgentRoutingEvent']>, 'type'>,
  | 'parentTraceId'
  | 'fromAgentId'
  | 'fromAgentSlug'
  | 'fromAgentName'
  | 'toAgentId'
  | 'toAgentSlug'
  | 'toAgentName'
  | 'reason'
> & {
  type: 'agent_transfer' | 'agent_return';
};

/** HAND-WRITTEN (`ReplyCheckEvent.violations` is a `JsonNode`): one rule violation found by a reply check. */
export interface ReplyCheckViolation {
  rule: string;
  message: string;
}

/**
 * A reply check (`runtime.guardrails`) on a turn's final reply. `violations` = found on the draft,
 * `finalViolations` = left on the delivered reply, `attempts` = corrective re-prompts made.
 */
export type ReplyCheckTimelineEvent = Dto<
  Omit<
    Own<Schemas['ReplyCheckEvent']>,
    'type' | 'outcome' | 'checks' | 'violations' | 'finalViolations'
  >,
  'parentTraceId' | 'latencyMs' | 'tokensIn' | 'tokensOut' | AttributionKeys
> & {
  type: 'reply_check';
  outcome: 'passed' | 'corrected' | 'kept_draft' | 'observed' | 'error';
  checks: string[];
  violations: ReplyCheckViolation[];
  finalViolations: ReplyCheckViolation[];
};

/**
 * The routing loop hit its per-turn hop cap (`hops` of `maxHops`). `agent*` = the agent of the last
 * hop; `fallback` = no hop produced text, so the reply was replaced by the configured fallback.
 */
export type HopCapReachedTimelineEvent = Dto<
  Omit<Own<Schemas['HopCapReachedEvent']>, 'type'>,
  AttributionKeys
> & {
  type: 'hop_cap_reached';
};

/**
 * The conversation's creation (`CONVERSATION_INIT` trace row): always the first event, always a root.
 * `metadata` (a `JsonNode` in the spec) is what was resolvable at creation (`principalId`,
 * `environmentId`, `branch`, ...).
 */
export type ConversationInitTimelineEvent = Full<
  Omit<Own<Schemas['ConversationInitEvent']>, 'type' | 'metadata'>
> & {
  type: 'conversation_init';
  metadata: Record<string, unknown> | null;
};

/** `kind` of a human-handoff marker (bare string in the spec; `conversation_handoff_events.kind`). */
export type HandoffEventKind = 'requested' | 'started' | 'ended' | 'failed' | 'relay_failed' | 'relayed';

/**
 * A human-handoff marker (`conversation_handoff_events`). `detail` (a `JsonNode` in the spec) carries
 * the agent (`{agent: {id, name, avatarUrl}}`) for `started`, the error for failures, etc. `kind` keeps
 * `string` in the union so a newer backend kind still renders.
 */
export type HandoffTimelineEvent = Full<
  Omit<Own<Schemas['HandoffEvent']>, 'type' | 'kind' | 'detail'>
> & {
  type: 'handoff';
  kind: HandoffEventKind | (string & {});
  detail: Record<string, unknown> | null;
};

export type TimelineEvent =
  | ConversationInitTimelineEvent
  | HandoffTimelineEvent
  | MessageTimelineEvent
  | ToolCallTimelineEvent
  | KbRetrievalTimelineEvent
  | StateUpdateTimelineEvent
  | AgentInvocationStartTimelineEvent
  | AgentInvocationEndTimelineEvent
  | AgentRoutingTimelineEvent
  | ReplyCheckTimelineEvent
  | HopCapReachedTimelineEvent;

/** `GET`/`POST .../conversations/{id}/active-agent(/reset)` — `stack` bottom first, empty = root active. */
export type ActiveAgentView = Full<
  Omit<Schemas['ActiveAgentView'], 'rootAgent' | 'activeAgent' | 'stack'>
> & {
  rootAgent: AgentRef;
  activeAgent: AgentRef;
  stack: (Dto<Omit<Schemas['StackEntryView'], 'agent' | 'from'>, 'reason' | 'at'> & {
    agent: AgentRef;
    from: AgentRef | null;
  })[];
};

/** `events`/`metadata`/`activeAgentStack` are narrowed from the spec's untyped unions and `JsonNode`s. */
export type ConversationTimeline = Dto<
  Omit<
    Schemas['ConversationTimeline'],
    'events' | 'currentState' | 'metadata' | 'activeAgentStack'
  >,
  'agentSlug' | 'agentName'
> &
  Pick<Schemas['ConversationTimeline'], 'currentState'> & {
    events: TimelineEvent[];
    /** See `ConversationSummary.metadata`. */
    metadata?: Record<string, string> | null;
    /** Raw `conversations.active_agent_stack` (`[{agentId, reason, fromAgentId, at}]`); null = root active. */
    activeAgentStack?:
      | {
          agentId: string;
          reason?: string | null;
          fromAgentId?: string | null;
          at?: string | null;
        }[]
      | null;
  };

// ---- Agent x-ray graph (`GET .../environments/{envId}/agents/{agentId}/graph`) ---

export type AgentGraphNode = Dto<Schemas['AgentNode'], 'slug' | 'name'>;

export type AgentGraphToolNode = Dto<Schemas['ToolNode'], 'slug' | 'description' | 'kind'>;

export type AgentGraphKnowledgeBaseNode = Dto<Schemas['KnowledgeBaseNode'], 'slug'>;

export type AgentGraphSubagentNode = Dto<
  Omit<Schemas['SubagentNode'], 'mode'>,
  'slug' | 'name' | 'entryCondition' | 'exitCondition'
> & { mode: SubagentEdgeMode };

export type AgentGraph = {
  agent: AgentGraphNode;
  tools: AgentGraphToolNode[];
  knowledgeBases: AgentGraphKnowledgeBaseNode[];
  subagents: AgentGraphSubagentNode[];
};

// ---- Outbound webhook subscriptions -----------------------------------------

export type WebhookSubscription = Full<Schemas['WebhookSubscriptionSummary']>;

/** `POST .../webhooks`'s success body — the only response carrying the plaintext HMAC `secret`. */
export type CreatedWebhookSubscription = Full<
  Omit<Schemas['CreatedWebhookSubscriptionResponse'], 'summary'>
> & {
  summary: WebhookSubscription;
};

/** HAND-WRITTEN: `events` entries are bare strings in the spec. Every designed event is selectable. */
export type WebhookEventType =
  | 'conversation.started'
  | 'conversation.ended'
  | 'message.received'
  | 'message.sent'
  | 'tool.called'
  | 'runtime.session.start'
  | 'runtime.session.end'
  | 'conversation.handoff.requested'
  | 'conversation.handoff.started'
  | 'conversation.handoff.ended';

// ---- Functions ---------------------------------------------------------------
//
// Deterministic step pipelines (docs/functions.md). The definition (`function.yaml`) is a
// `JsonNode` in the spec, so its shapes are HAND-WRITTEN; the summary/run DTOs alias the schemas.

export type FunctionParamType = 'string' | 'number' | 'integer' | 'boolean' | 'object' | 'array';

export interface FunctionParamSpec {
  type: FunctionParamType;
  required?: boolean;
  default?: unknown;
  description?: string;
}

export type FunctionTriggerType =
  | 'conversation.started'
  | 'turn.started'
  | 'transcript.ended'
  | 'transcript.timeout'
  | 'handoff.ended';

export interface FunctionTrigger {
  on: FunctionTriggerType;
  /** Optional JSONata guard; false = the run is recorded as SKIPPED. */
  when?: string;
}

export type FunctionStepType =
  | 'llm'
  | 'if'
  | 'switch'
  | 'transform'
  | 'set_state'
  | 'call_tool'
  | 'webhook'
  | 'end';

/** One step object exactly as it appears in `function.yaml` — type-specific fields per `type`. */
export interface FunctionStep {
  id: string;
  type: FunctionStepType;
  next?: string;
  [field: string]: unknown;
}

export interface FunctionDefinition {
  slug: string;
  name?: string;
  description?: string;
  params?: Record<string, FunctionParamSpec>;
  triggers?: FunctionTrigger[];
  startStepId?: string;
  steps: FunctionStep[];
}

/** Run `status` is a bare string in the spec. */
export type FunctionRunStatus = 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'SKIPPED';

type FunctionLastRun = Full<Omit<Schemas['LastRun'], 'status'>> & { status: FunctionRunStatus };

export type FunctionSummary = Dto<
  Omit<Schemas['FunctionSummary'], 'syncStatus' | 'lastRun'>,
  'name' | 'description'
> & {
  syncStatus: SyncStatus;
  lastRun: FunctionLastRun | null;
};

export type FunctionDto = Dto<
  Omit<Schemas['FunctionDto'], 'syncStatus' | 'lastRun' | 'definition'>,
  'name' | 'description' | 'sourceCommitSha' | 'sourceBlobSha'
> & {
  syncStatus: SyncStatus;
  lastRun: FunctionLastRun | null;
  definition: FunctionDefinition;
};

type FunctionRunNullable = 'functionId' | 'conversationId' | 'error' | 'finishedAt' | 'durationMs';

export type FunctionRunSummary = Dto<
  Omit<Schemas['FunctionRunSummary'], 'status'>,
  FunctionRunNullable
> & {
  status: FunctionRunStatus;
};

/** Step `status` is a bare string in the spec. */
export type FunctionStepStatus = 'SUCCEEDED' | 'FAILED' | 'SKIPPED' | 'DRY';

/** HAND-WRITTEN: `FunctionRunDto.steps` is a `JsonNode` in the spec. */
export interface FunctionStepTrace {
  stepId: string;
  type: string;
  status: FunctionStepStatus;
  startedAt: string;
  finishedAt: string;
  durationMs: number;
  input: unknown;
  output: unknown;
  error: string | null;
  usage: { inputTokens: number; outputTokens: number } | null;
}

/** `id` is null on a `/functions/test` run (not stored); `testRunId` is only on `POST .../functions/test`. */
export type FunctionRunDto = Dto<
  Omit<Schemas['FunctionRunDto'], 'status' | 'params' | 'output' | 'steps' | 'testRunId'>,
  'id' | FunctionRunNullable | 'sourceCommitSha' | 'triggeredBy'
> &
  Pick<Schemas['FunctionRunDto'], 'testRunId'> & {
    status: FunctionRunStatus;
    params: Record<string, unknown>;
    output: unknown;
    steps: FunctionStepTrace[];
  };

export type FunctionValidationError = Full<Schemas['SkillIssue']>;

/** `POST .../functions/validate` (`ValidationResult`, shared with skills — `skill` is unused here). */
export type FunctionValidationResult = Full<Pick<Schemas['ValidationResult'], 'valid'>> & {
  errors: FunctionValidationError[];
};

/** `definition`/`params` are `JsonNode`s and `trigger` a bare string in the spec. */
export type FunctionTestRequest = Omit<
  Schemas['FunctionTestRequest'],
  'definition' | 'params' | 'trigger'
> & {
  definition: FunctionDefinition;
  params?: Record<string, unknown>;
  trigger?: 'manual' | FunctionTriggerType;
};

export type FunctionRunRequest = Omit<Schemas['FunctionRunRequest'], 'params'> & {
  params?: Record<string, unknown>;
};

/**
 * HAND-WRITTEN (the change-proposal result is an opaque `object` in the spec): success body of
 * create / change / delete — a direct commit or, in a protected environment, a pull request.
 */
export interface FunctionChangeResult {
  syncStatus?: SyncStatus;
  sourceCommitSha?: string;
  sourceBlobSha?: string;
  pendingPrUrl?: string;
  prNumber?: number;
  branchName?: string;
  /** Only on create. */
  id?: string;
}

/**
 * HAND-WRITTEN: `GET /api/v1/conversations/{id}/system-variables` (`SystemVariablesView`) has both
 * fields as opaque objects in the spec; the inner shape is from the Java source
 * (docs/system-variables.md).
 */
export interface ConversationSystemVariables {
  values: Record<string, unknown>;
  clock: {
    /** `wall` = no pin; `advancing` = pinned and moving with wall time; `frozen` = pinned and still. */
    mode: 'wall' | 'advancing' | 'frozen';
    pinned: boolean;
    frozen: boolean;
    override: string | null;
    now: string;
    wallNow: string;
    createdAt: string | null;
    timezone: string;
  };
}
