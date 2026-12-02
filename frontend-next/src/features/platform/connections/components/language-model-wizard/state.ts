/**
 * Language-model wizard state (contract §1): one draft object that survives step navigation, plus
 * the pure helpers that derive request bodies, sub-labels and default selections from it.
 */

import {
  credentialBody,
  credentialRefOf,
  type CredentialState
} from '@/components/platform/connection-wizard/credentials';
import type {
  ModelConfigOption,
  ModelCredentialRequest,
  ModelTestRequest
} from '@/features/platform/connections/api/service';
import type {
  DiscoveredModel,
  ModelConnectionDeleteImpact,
  ModelConnectionDetail,
  ModelConnectionPayload,
  ModelKind,
  ModelLimits,
  ModelSelection,
  ModelTestResult,
  RoleSuccessor,
  VerifyCredentialsResult
} from '@/features/platform/connections/types';

const ROLE_NOUN: Record<RoleSuccessor['role'], { what: string; users: string }> = {
  DEFAULT_CHAT: { what: 'default chat model', users: 'agents' },
  DEFAULT_EMBEDDING: { what: 'default embedding model', users: 'knowledge bases' }
};

/**
 * The delete confirmation's body: names exactly which model becomes each vacated project
 * default, or that none will (the backend only ever picks a kind-matching model whose connection
 * last passed its test). `impact` null = it couldn't be loaded: say what the rule is, don't guess.
 */
export function deleteConfirmText(
  impact: ModelConnectionDeleteImpact | null,
  providerLabel: (provider: string) => string
): string {
  const tail = 'This can’t be undone.';
  if (!impact)
    return `If it holds a project default, the default moves to another connected model whose last test passed, or is left unset. ${tail}`;
  if (impact.roles.length === 0)
    return `Its models can’t be in use by any agent or knowledge base. The project defaults don’t change. ${tail}`;
  const lines = impact.roles.map((r) => {
    const noun = ROLE_NOUN[r.role];
    if (!r.modelConfigId || !r.modelId)
      return `It’s the project ${noun.what}. No other connected model of that kind passed its last test, so the project will have no ${noun.what} until you choose one.`;
    const where = r.connectionName ?? (r.provider ? providerLabel(r.provider) : 'another connection');
    return `It’s the project ${noun.what}: ${where} · ${r.modelId} becomes the ${noun.what}.`;
  });
  return `${lines.join(' ')} ${tail}`;
}

export const STEP_KEYS = ['credentials', 'models', 'test', 'environments'] as const;

export const DEFAULT_PROMPT = 'Has order #4821 shipped yet?';
export const DEFAULT_LIMITS: ModelLimits = {
  maxOutputTokens: 2048,
  timeoutSeconds: 30,
  retries: 2
};

export interface Draft {
  name: string;
  cred: CredentialState;
  /** Last verify result + the credential snapshot it belongs to (a changed key needs re-verifying). */
  verify: VerifyCredentialsResult | null;
  verifiedFor: string | null;
  /** Discovered models (whole list) and the provider-reported total. */
  discovered: DiscoveredModel[] | null;
  discoveredTotal: number | null;
  models: ModelSelection[];
  limits: ModelLimits;
  fallbackId: string | null;
  /** environmentId → enabled. */
  envs: Record<string, boolean>;
  prompt: string;
  test: ModelTestResult | null;
  /** `testHash(draft)` at the time `test` ran — a mismatch means the test is stale. */
  testedFor: string | null;
  /** 409 `test_required` message from the last save, shown on the Test step. */
  testRequired: string | null;
}

export function isChatKind(kind: ModelKind) {
  return kind !== 'EMBEDDING';
}

/** 1 000 000 → 1M · 200 000 → 200K · 8 000 → 8K. */
export function formatContext(n: number | null | undefined) {
  if (!n) return '—';
  if (n >= 1_000_000) return `${Math.round((n / 1_000_000) * 10) / 10}M`;
  if (n >= 1000) return `${Math.round(n / 1000)}K`;
  return String(n);
}

/** 4096 → "4,096"; a missing value (a saved connection without that limit) → "—". */
export function formatInt(n: number | null | undefined) {
  return typeof n === 'number' && Number.isFinite(n) ? n.toLocaleString('en-US') : '—';
}

/**
 * Why a fallback option isn't known-good, read from the right field: "(last test failed)" only when
 * the owning connection's `lastTest.status` is FAILED. A passed connection that's merely missing a
 * key in some environment (Mock gateway, R3 group 3) says that instead.
 */
export function fallbackNote(o: Pick<ModelConfigOption, 'connectionId' | 'lastTestStatus' | 'credentialProblem'>): string {
  if (!o.connectionId) return '';
  if (o.lastTestStatus === 'FAILED') return ' (last test failed)';
  if (o.credentialProblem) return ' (no key in some environments)';
  return '';
}

/**
 * Project defaults another connection already holds. While one is held, this connection doesn't
 * get that role unless the user explicitly picks "Make default" (the wizard used to
 * preselect both roles, and saving silently moved the project default to the new connection).
 */
export interface ExistingDefaults {
  chat: boolean;
  embedding: boolean;
}

const NO_EXISTING_DEFAULTS: ExistingDefaults = { chat: false, embedding: false };

/**
 * The provider's suggested starting selection: the first two chat models on, the first embedding
 * model on, everything else (reasoning, older) off. The first chat / embedding model is marked as
 * the project default only when no other connection holds that default yet.
 */
export function defaultSelection(
  models: DiscoveredModel[],
  existing: ExistingDefaults = NO_EXISTING_DEFAULTS
): ModelSelection[] {
  // Backend may flag the provider's suggested models (`suggested: true`); use them when present.
  const flagged = models.filter(
    (m) => typeof (m as { suggested?: boolean }).suggested === 'boolean'
  );
  if (flagged.length > 0)
    return normalizeRoles(
      models,
      models.map((m) => ({
        id: m.id,
        enabled: !!m.suggested,
        role: null
      })),
      existing
    );
  let chatOn = 0;
  let embOn = 0;
  return models.map((m) => {
    if (m.kind === 'EMBEDDING') {
      const on = embOn++ === 0;
      return {
        id: m.id,
        enabled: on,
        role: on && !existing.embedding ? 'DEFAULT_EMBEDDING' : null
      };
    }
    if (m.kind === 'CHAT' || m.kind === 'CHAT_TOOLS') {
      const i = chatOn++;
      return {
        id: m.id,
        enabled: i < 2,
        role: i === 0 && !existing.chat ? 'DEFAULT_CHAT' : null
      };
    }
    return { id: m.id, enabled: false, role: null };
  });
}

/** Merge a saved selection (manage mode) into a freshly discovered list; saved-only ids are kept. */
export function mergeSelection(
  discovered: DiscoveredModel[],
  saved: ModelSelection[],
  existing: ExistingDefaults = NO_EXISTING_DEFAULTS
): { list: DiscoveredModel[]; models: ModelSelection[] } {
  const known = new Set(discovered.map((m) => m.id));
  const extra: DiscoveredModel[] = saved
    .filter((s) => !known.has(s.id))
    // Not in the provider's list (discovery failed or the model was retired): guess the kind from the id.
    .map((s) => ({
      id: s.id,
      kind: /embed/i.test(s.id) ? 'EMBEDDING' : 'CHAT',
      contextTokens: null
    }));
  const list = [...discovered, ...extra];
  const byId = new Map(saved.map((s) => [s.id, s]));
  return {
    list,
    models: normalizeRoles(
      list,
      list.map((m) => byId.get(m.id) ?? { id: m.id, enabled: false, role: null }),
      existing
    )
  };
}

/**
 * At most one default per kind among enabled models. When this connection holds a role and its
 * holder is turned off, the role moves to another enabled model of the same kind. A role another
 * connection already holds (`existing`) is never filled in automatically, only kept when the user
 * picked it explicitly.
 */
export function normalizeRoles(
  list: DiscoveredModel[],
  models: ModelSelection[],
  existing: ExistingDefaults = NO_EXISTING_DEFAULTS
): ModelSelection[] {
  const kindOf = new Map(list.map((m) => [m.id, m.kind]));
  const hadRole = (role: string) => models.some((m) => m.role === role);
  const out = models.map((m) => (m.enabled ? m : { ...m, role: null }));
  for (const [role, chat] of [
    ['DEFAULT_CHAT', true],
    ['DEFAULT_EMBEDDING', false]
  ] as const) {
    const eligible = out.filter(
      (m) => m.enabled && isChatKind(kindOf.get(m.id) ?? 'CHAT') === chat
    );
    const holders = eligible.filter((m) => m.role === role);
    const heldElsewhere = chat ? existing.chat : existing.embedding;
    // Auto-fill only when nobody else holds the role, or this connection held it a moment ago.
    const keep = holders[0] ?? (!heldElsewhere || hadRole(role) ? eligible[0] : undefined);
    for (let i = 0; i < out.length; i++) {
      const m = out[i];
      if (m.role === role && m !== keep) out[i] = { ...m, role: null };
    }
    if (keep && keep.role !== role) out[out.indexOf(keep)] = { ...keep, role };
  }
  return out;
}

export function credentialKey(c: CredentialState) {
  return JSON.stringify(credentialBody(c)) + JSON.stringify(c.fields);
}

/** No key given (optional-key providers): nothing chosen and nothing pasted. */
export function noKey(c: CredentialState) {
  return c.mode === 'existing' ? !c.credentialRef : c.secretValue.trim().length === 0;
}

/** Credential + provider-field part shared by every request. Field values go in `extra` (schema keys). */
function credentialParts(c: CredentialState) {
  const fields = Object.fromEntries(
    Object.entries(c.fields).filter(([, v]) => v.trim().length > 0)
  );
  const body = credentialBody(c);
  const pasted = 'secretValue' in body && !!body.secretValue;
  return {
    credentialRef: noKey(c) ? null : (credentialRefOf(c) ?? null),
    ...(pasted
      ? {
          secretValue: body.secretValue,
          secretName: body.secretName,
          secretEnvironmentIds: body.secretEnvironmentIds
        }
      : {}),
    baseUrl: fields.baseUrl || null,
    ...(Object.keys(fields).length ? { extra: fields } : {})
  };
}

export function credentialRequest(provider: string, c: CredentialState): ModelCredentialRequest {
  const { credentialRef, baseUrl, ...rest } = credentialParts(c);
  return {
    provider,
    ...(credentialRef ? { credentialRef } : {}),
    ...(baseUrl ? { baseUrl } : {}),
    ...rest
  };
}

export function toPayload(provider: string, d: Draft, envIds: string[]): ModelConnectionPayload {
  return {
    provider,
    name: d.name.trim() || provider,
    ...credentialParts(d.cred),
    models: d.models.filter((m) => m.enabled),
    limits: limitsPayload(d.limits),
    fallback: d.fallbackId ? { modelConfigId: d.fallbackId } : null,
    environments: envIds.map((environmentId) => ({
      environmentId,
      enabled: d.envs[environmentId] ?? false
    })),
    testRunId: null
  };
}

/** Limits as sent: `promptCache` only while it is on (off = the exact pre-feature payload). */
export function limitsPayload(limits: ModelLimits): ModelLimits {
  const { promptCache, ...rest } = limits;
  return promptCache?.enabled ? { ...rest, promptCache: { enabled: true, ttl: promptCache.ttl } } : rest;
}

/**
 * How a provider reaches prompt caching (mirrors the backend's `PromptCacheConfig.Mode`):
 * `breakpoints` = cache breakpoints with a TTL (Anthropic, OpenAI-compatible gateways, Bedrock
 * Converse cache points for Claude / Nova models),
 * `automatic` = the provider caches on its own (OpenAI, Azure OpenAI; no TTL), `null` = not offered.
 */
export function promptCacheSupport(provider: string): 'breakpoints' | 'automatic' | null {
  switch (provider) {
    case 'ANTHROPIC':
    case 'OPENAI_COMPATIBLE':
    case 'OPENROUTER':
    case 'BEDROCK':
      return 'breakpoints';
    case 'OPENAI':
    case 'AZURE_OPENAI':
      return 'automatic';
    default:
      return null;
  }
}

export function toTestRequest(
  provider: string,
  d: Draft,
  envIds: string[],
  asAgentId: string | null
): ModelTestRequest {
  return {
    ...toPayload(provider, d, envIds),
    prompt: d.prompt.trim() || DEFAULT_PROMPT,
    asAgentId
  };
}

/**
 * Everything the draft test covers: credentials, enabled models + roles, limits, fallback. Changing
 * any of it after a pass invalidates the test. Environments / name / prompt are not covered.
 */
export function testHash(d: Draft) {
  return JSON.stringify([
    credentialKey(d.cred),
    d.models.filter((m) => m.enabled).map((m) => [m.id, m.role]),
    limitsPayload(d.limits),
    d.fallbackId
  ]);
}

export function isVerified(d: Draft) {
  return !!d.verify?.ok && d.verifiedFor === credentialKey(d.cred);
}

export function testPassed(d: Draft) {
  return !!d.test?.passed && d.testedFor === testHash(d);
}

export function fromDetail(detail: ModelConnectionDetail, base: Draft): Draft {
  const { baseUrl, extra } = detail;
  const cred: CredentialState = {
    ...base.cred,
    mode: 'existing',
    credentialRef: detail.credentialMode === 'NONE' ? null : detail.credentialRef,
    secretValue: '',
    fields: { ...extra, ...(baseUrl ? { baseUrl } : {}) }
  };
  return {
    ...base,
    name: detail.name,
    cred,
    verify: { ok: true, keyHint: detail.keyHint, message: null },
    verifiedFor: credentialKey(cred),
    models: detail.models,
    discoveredTotal: detail.discoveredTotal ?? null,
    // Any limit the saved row lacks (or no limits at all) renders as "—", never crashes a step.
    limits: {
      maxOutputTokens: detail.limits?.maxOutputTokens ?? null,
      timeoutSeconds: detail.limits?.timeoutSeconds ?? null,
      retries: detail.limits?.retries ?? null,
      ...(detail.limits?.promptCache?.enabled
        ? { promptCache: { enabled: true, ttl: detail.limits.promptCache.ttl === '1h' ? '1h' : '5m' } }
        : {})
    },
    fallbackId: detail.fallback?.modelConfigId ?? null,
    envs: Object.fromEntries(detail.environments.map((e) => [e.environmentId, e.enabled]))
  };
}

/** `base`, or `base 2`, `base 3`, … when another connection already has that name. */
export function distinctName(base: string, taken: string[]): string {
  const used = new Set(taken.map((n) => n.trim().toLowerCase()));
  if (!used.has(base.trim().toLowerCase())) return base;
  for (let i = 2; ; i++) {
    const candidate = `${base} ${i}`;
    if (!used.has(candidate.toLowerCase())) return candidate;
  }
}
