/**
 * Models & data connections — domain types, hand-authored from `docs/integrations-contract.md` (v2).
 * None of these endpoints are in the checked-in OpenAPI snapshot yet, so nothing here
 * is derived from `src/types/generated/platform-api.d.ts`; re-check against the Java DTOs
 * (`backend/platform-api/.../controller`) once they land and the snapshot is recaptured.
 */

export type ConnectionType = 'LANGUAGE_MODEL' | 'RERANKER' | 'VECTOR_DATABASE';

/** URL segment for each type (`/models/connect/[type]/[provider]`). */
export type ConnectionTypeSlug = 'language-model' | 'reranker' | 'vector-database';

export const TYPE_SLUGS: Record<ConnectionType, ConnectionTypeSlug> = {
  LANGUAGE_MODEL: 'language-model',
  RERANKER: 'reranker',
  VECTOR_DATABASE: 'vector-database'
};

export const TYPE_FROM_SLUG: Record<ConnectionTypeSlug, ConnectionType> = {
  'language-model': 'LANGUAGE_MODEL',
  reranker: 'RERANKER',
  'vector-database': 'VECTOR_DATABASE'
};

/** Singular label (wizard type badge, breadcrumb, Connected table "Type" column). */
export const TYPE_LABELS: Record<ConnectionType, string> = {
  LANGUAGE_MODEL: 'Language model',
  RERANKER: 'Reranker',
  VECTOR_DATABASE: 'Vector database'
};

export type CredentialStatus = 'OK' | 'MISSING' | 'INVALID';

// ---------------------------------------------------------------------------------------------
// Catalog page
// ---------------------------------------------------------------------------------------------

export interface ConnectionEnvironment {
  environmentId: string;
  envName: string;
  enabled: boolean;
  credentialStatus: CredentialStatus;
  /** Short reason rendered after the env name in a red chip (`staging · no key`), or null. */
  problem: string | null;
}

export interface ConnectionLastTest {
  status: 'PASSED' | 'FAILED';
  at: string;
  failedEnvironment: string | null;
}

export interface ConnectionSummary {
  id: string;
  type: ConnectionType;
  provider: string;
  name: string;
  /** Server-built design copy, e.g. "3 models · default for agents". */
  subtitle: string;
  environments: ConnectionEnvironment[];
  lastTest: ConnectionLastTest | null;
  action: 'MANAGE' | 'FIX';
}

export interface CatalogEntry {
  type: ConnectionType;
  provider: string;
  name: string;
  tagline: string;
  status: 'GA' | 'COMING_SOON';
  connectedConnectionId: string | null;
  docsUrl: string | null;
  /** Optional connection-field schema (not in contract v2 yet — requested); see provider-fields.ts. */
  fields?: VectorDbField[] | null;
  needsKey?: boolean | null;
}

// ---------------------------------------------------------------------------------------------
// Credentials (shared by all three wizards)
// ---------------------------------------------------------------------------------------------

/** Either an existing environment secret (`secrets.OPENAI_KEY`) or a pasted value. */
export interface CredentialInput {
  credentialRef?: string;
  secretValue?: string;
  /** When pasting: the env-var name to store it under (`OPENAI_KEY`) and which envs get it. */
  secretName?: string;
  secretEnvironmentIds?: string[];
  baseUrl?: string;
  /** Azure: deployment / api version; Bedrock: region. Provider-specific extras. */
  extra?: Record<string, string>;
}

export interface VerifyCredentialsResult {
  ok: boolean;
  /** `••••9f2a` — last 4 chars computed server-side. */
  keyHint: string | null;
  message: string | null;
}

/** 409 body when saving without a passing test from the last 15 minutes for the same payload. */
export interface TestRequiredError {
  errorCode: 'test_required';
  message: string;
}

/** 409 `IN_USE` (turning off a model / deleting a connection something still uses). */
export interface InUseError {
  errorCode: 'IN_USE';
  message: string;
  usedBy?: unknown;
}

export function isInUseError(e: unknown): e is InUseError {
  return !!e && typeof e === 'object' && (e as { errorCode?: string }).errorCode === 'IN_USE';
}

export function isTestRequiredError(e: unknown): e is TestRequiredError {
  return !!e && typeof e === 'object' && (e as { errorCode?: string }).errorCode === 'test_required';
}

// ---------------------------------------------------------------------------------------------
// Language models
// ---------------------------------------------------------------------------------------------

export type ModelKind = 'CHAT_TOOLS' | 'CHAT' | 'REASONING' | 'EMBEDDING';

export const MODEL_KIND_LABELS: Record<ModelKind, string> = {
  CHAT_TOOLS: 'Chat · tools',
  CHAT: 'Chat',
  REASONING: 'Reasoning',
  EMBEDDING: 'Embedding'
};

export interface DiscoveredModel {
  id: string;
  kind: ModelKind;
  contextTokens: number | null;
  dimensions?: number | null;
  /** Backend's suggested default selection. */
  suggested?: boolean | null;
}

export interface DiscoverResult {
  total: number;
  models: DiscoveredModel[];
}

export type ModelRole = 'DEFAULT_CHAT' | 'DEFAULT_EMBEDDING' | null;

export interface ModelSelection {
  id: string;
  enabled: boolean;
  role: ModelRole;
}

/** Prompt-cache lifetime per breakpoint (docs/prompt-caching.md). */
export type PromptCacheTtl = '5m' | '1h';

/** `limits.promptCache`: absent / null = off (the default). */
export interface PromptCacheSetting {
  enabled: boolean;
  ttl: PromptCacheTtl;
}

/** The backend's `Limits` is all `Integer`: a saved connection may come back without any of them. */
export interface ModelLimits {
  maxOutputTokens: number | null;
  timeoutSeconds: number | null;
  retries: number | null;
  /** Omitted (not sent) while caching is off, so the payload stays what it was before. */
  promptCache?: PromptCacheSetting | null;
}

export interface ModelConnectionPayload {
  provider: string;
  name: string;
  credentialRef: string | null;
  /** Only when the user pasted a key (never echoed back by the server). */
  secretValue?: string;
  secretName?: string;
  secretEnvironmentIds?: string[];
  baseUrl?: string | null;
  extra?: Record<string, string>;
  models: ModelSelection[];
  limits: ModelLimits;
  fallback: { modelConfigId: string } | null;
  environments: { environmentId: string; enabled: boolean }[];
  testRunId?: string | null;
}

export interface ModelTestToolCall {
  name: string;
  argsPreview: string;
}

export interface ModelTestReply {
  modelId: string;
  isDefault: boolean;
  /** Null when the call failed (then `error` is set). */
  latencyMs: number | null;
  firstTokenMs?: number | null;
  inputTokens: number | null;
  outputTokens: number | null;
  toolCalls: (ModelTestToolCall & { validArguments?: boolean | null; argsValid?: boolean | null })[] | null;
  text: string | null;
  error?: string | null;
}

export interface TestCheck {
  key: string;
  label: string;
  ok: boolean;
  detail: string | null;
}

export interface ModelTestResult {
  testRunId: string;
  passed: boolean;
  checksPassed: number;
  checksTotal: number;
  estimatedCostUsd: number | null;
  costIsApproximate?: boolean;
  /** Environment whose secret/agent the draft test ran with. */
  environmentName?: string | null;
  /** How tool calls were handled — the real backend runs them `LIVE`. */
  toolExecution?: string | null;
  replies: ModelTestReply[];
  checks: TestCheck[];
}

export interface ModelConnectionDetail extends ModelConnectionPayload {
  id: string;
  /** SECRET_REF | LEGACY_API_KEY | NONE (keyless endpoint, e.g. local Ollama). */
  credentialMode?: string | null;
  keyHint: string | null;
  /** Full per-environment availability incl. credential status. */
  environmentStatus: ConnectionEnvironment[];
  /** Discovered total at last save (for "3 of 42"). */
  discoveredTotal?: number | null;
}

/**
 * `GET /model-connections/{id}/delete-impact`: per project-default role the delete vacates, the
 * model that takes it over (a healthy, kind-matching one; null ids = the role is left unset).
 */
export interface RoleSuccessor {
  role: 'DEFAULT_CHAT' | 'DEFAULT_EMBEDDING';
  modelConfigId: string | null;
  modelId: string | null;
  connectionId: string | null;
  connectionName: string | null;
  provider: string | null;
}

export interface ModelConnectionDeleteImpact {
  roles: RoleSuccessor[];
}

// ---------------------------------------------------------------------------------------------
// Rerankers
// ---------------------------------------------------------------------------------------------

export interface RerankerModelCard {
  id: string;
  description: string;
}

export interface RerankerPayload {
  /** Provider connection-field values (sent as `config` by the service). */
  extra?: Record<string, string>;
  provider: string;
  name: string;
  credentialRef: string | null;
  secretValue?: string;
  secretName?: string;
  secretEnvironmentIds?: string[];
  baseUrl?: string | null;
  model: string;
  candidates: number;
  keepTop: number;
  /** Backend `Double`: null when no cutoff was saved. */
  minScore: number | null;
  attachKnowledgeBaseIds: string[];
  testRunId?: string | null;
}

export interface RerankerPassage {
  rank: number;
  title: string;
  source: string;
  score: number;
  chunkId?: string;
  /** Positive = moved up, negative = moved down (after list only). */
  movedBy?: number;
}

export interface RerankerDropped {
  title: string;
  source: string;
  score: number;
  reason: string;
}

export interface RerankerTestResult {
  testRunId: string;
  passed: boolean;
  rerankedCount: number;
  latencyMs: number;
  knowledgeBase: { id: string; name: string; docCount: number };
  before: RerankerPassage[];
  after: RerankerPassage[];
  dropped: RerankerDropped[];
  /** Null when the test failed (then `message` explains why). */
  summary: string | null;
  message?: string | null;
  keyHint?: string | null;
}

export interface RerankerDetail extends RerankerPayload {
  id: string;
  keyHint: string | null;
  environments?: ConnectionEnvironment[];
  warnings?: string[];
}

// ---------------------------------------------------------------------------------------------
// Vector databases
// ---------------------------------------------------------------------------------------------

export interface VectorDbField {
  key: string;
  label: string;
  type: 'text' | 'url' | 'select' | 'number';
  required: boolean;
  placeholder?: string | null;
  help?: string | null;
  options?: { value: string; label: string }[] | null;
}

export type Similarity = 'COSINE' | 'DOT_PRODUCT' | 'EUCLIDEAN';
export type MetadataFieldType = 'TEXT' | 'KEYWORD' | 'DATE' | 'NUMBER' | 'BOOLEAN';

export interface MetadataField {
  name: string;
  type: MetadataFieldType;
  filterable: boolean;
}

export interface VectorDbIndex {
  mode: 'CREATE' | 'EXISTING';
  collectionName: string;
  embeddingModelConfigId: string | null;
  dimensions: number | null;
  similarity: Similarity;
  separatePerEnvironment: boolean;
  metadataFields: MetadataField[];
}

export interface VectorDbPayload {
  provider: string;
  name: string;
  connection: Record<string, string>;
  credentialRef: string | null;
  secretValue?: string;
  secretName?: string;
  secretEnvironmentIds?: string[];
  index: VectorDbIndex;
  useInKnowledge: { mode: 'MOVE' | 'START_FRESH'; knowledgeBaseIds: string[] };
  skippedEnvironments: string[];
  testRunId?: string | null;
}

export type VectorStepStatus = 'OK' | 'FAILED' | 'SKIPPED';

export interface VectorTestStep {
  key: string;
  label: string;
  results: Record<string, { status: VectorStepStatus; latencyMs?: number | null; code?: string | null }>;
}

export interface VectorTestProblem {
  environmentId: string;
  envName: string;
  title: string;
  detail: string;
}

export interface VectorTestResult {
  testRunId: string;
  passed: boolean;
  failedChecks: number;
  /** Real backend: the matrix's columns (env id, name, that env's collection name). */
  environments?: { environmentId: string; envName: string; collectionName: string }[];
  steps: VectorTestStep[];
  problems: VectorTestProblem[];
  sampleSearch: {
    environmentName: string;
    query: string;
    results: { text: string; score: number; expected: boolean }[];
  } | null;
}

export interface VectorDbDetail extends VectorDbPayload {
  id: string;
  keyHint: string | null;
  builtIn?: boolean;
  /** Per-environment status incl. that env's collection name and last test status. */
  environments?: (ConnectionEnvironment & { collectionName?: string | null; lastTestStatus?: string | null })[];
  warnings?: string[];
}
