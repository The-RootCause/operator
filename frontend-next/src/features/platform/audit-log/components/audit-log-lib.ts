import { Icons } from '@/components/icons';
import type { PillTone } from '@/components/platform/ds';
import type { AuditActorType, AuditLogEntry } from '@/types/platform';

/** Pure helpers for the org audit log (labels, wording, filtering, CSV export). See `audit-log-table.tsx`. */

export const ACTOR_LABEL: Record<AuditActorType, string> = {
  USER: 'People',
  GITHUB: 'GitHub',
  SYSTEM: 'System',
  AGENT: 'Agents'
};
export const ACTOR_TYPES = Object.keys(ACTOR_LABEL) as AuditActorType[];

/** Past-tense verbs for the last segment of an action (`tool.deleted`, `REVOKE`, …). */
export const VERBS: Record<string, string> = {
  create: 'created',
  created: 'created',
  add: 'added',
  added: 'added',
  update: 'updated',
  updated: 'updated',
  upsert: 'saved',
  replace: 'changed',
  delete: 'deleted',
  deleted: 'deleted',
  remove: 'removed',
  removed: 'removed',
  revoke: 'revoked',
  revoked: 'revoked',
  committed: 'edited',
  proposed_pr: 'proposed a change to',
  merge: 'merged',
  merged: 'merged',
  start: 'started',
  started: 'started',
  // `conversation.message` — "Dev User sent a message in conversation …" (was "Dev User message
  // conversation …").
  message: 'sent a message in',
  response: 'replied in',
  configure: 'configured',
  reindex: 'reindexed',
  reindexed: 'reindexed',
  sync: 'synced',
  resolve: 'resolved'
};

export function verbOf(action: string) {
  const last = action.split('.').pop()!.toLowerCase();
  return VERBS[last] ?? last.replace(/_/g, ' ');
}

/**
 * Readable noun per stored entity type, keyed case-insensitively (stored values mix `tool` and
 * `WebhookSubscription`). Also the entity filter's option list, so types with no event in the
 * current window are still offered; unknown types fall back to `entityNounFallback`.
 */
export const ENTITY_NOUN: Record<string, string> = {
  agent: 'agent',
  environment: 'environment',
  tool: 'tool',
  knowledgebase: 'knowledge base',
  conversation: 'conversation',
  agenttoolgrants: 'tool access of agent',
  agentknowledgebaselinks: 'knowledge bases of agent',
  subagentedge: 'subagent link',
  apikey: 'API key',
  runtimeapikey: 'runtime API key',
  ssoconfig: 'single sign-on',
  githubappconfig: 'GitHub App',
  webhooksubscription: 'webhook',
  modelconfig: 'model',
  modelconnection: 'model connection',
  environmentvariable: 'variable',
  statevariabledeclaration: 'state variable',
  syncconflict: 'sync conflict'
};

/** Filter-menu label per entity type (the noun above reads oddly on its own for a couple). */
export const ENTITY_FILTER_LABEL: Record<string, string> = {
  agenttoolgrants: 'agent tool access',
  agentknowledgebaselinks: 'agent knowledge bases'
};

/** `EnvironmentVariable` / `KNOWLEDGE_BASE` → `environment variable` / `knowledge base`. */
export function entityNounFallback(t: string) {
  return t
    .replace(/_/g, ' ')
    .replace(/([a-z])([A-Z])/g, '$1 $2')
    .toLowerCase();
}

export function entityNoun(t: string) {
  return ENTITY_NOUN[t.toLowerCase()] ?? entityNounFallback(t);
}

export function entityFilterLabel(t: string) {
  const label = ENTITY_FILTER_LABEL[t.toLowerCase()] ?? entityNoun(t);
  return label.charAt(0).toUpperCase() + label.slice(1);
}

/**
 * A stored entity type as lowerCamelCase, whatever convention it was written in:
 * `WebhookSubscription` → `webhookSubscription`, `ENVIRONMENT` → `environment`,
 * `KNOWLEDGE_BASE` → `knowledgeBase`, `tool` → `tool`. (Lower-casing only the first character
 * turned `ENVIRONMENT` into `eNVIRONMENT`.)
 */
export function lowerCamel(t: string): string {
  const words = t
    .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
    .split(/[\s_\-.]+/)
    .filter(Boolean);
  return words
    .map((w, i) => {
      const lower = w.toLowerCase();
      return i === 0 ? lower : lower.charAt(0).toUpperCase() + lower.slice(1);
    })
    .join('');
}

/**
 * One naming convention for every event: `entity.verb` (`webhookSubscription.updated`), matching
 * the dotted actions the git-backed writes already record (`tool.change.committed` stays as is).
 */
export function canonicalEvent(e: AuditLogEntry): string {
  if (e.action.includes('.')) return e.action;
  const entity = lowerCamel(e.entityType);
  const verb = e.action.toLowerCase();
  const past = { upsert: 'saved', replace: 'replaced' }[verb] ?? VERBS[verb] ?? verb;
  return `${entity}.${past.replace(/\s+/g, '_')}`;
}

export function toneOf(e: AuditLogEntry): PillTone {
  const a = e.action.toLowerCase();
  if (['delete', 'revoke', 'remove', 'conflict'].some((x) => a.includes(x))) return 'danger';
  if (['create', 'add', 'resolve', 'merge'].some((x) => a.includes(x))) return 'success';
  if (e.actorType === 'SYSTEM') return 'neutral';
  return 'primary';
}

export const TONE_ICON: Record<string, keyof typeof Icons> = {
  danger: 'trash',
  success: 'add',
  primary: 'edit',
  neutral: 'settings'
};

/** Audit-log row glyphs by event kind: merge, account_tree (subagent), construction (tool grant). */
export function glyphOf(e: AuditLogEntry): keyof typeof Icons | null {
  const a = `${e.entityType} ${e.action}`.toLowerCase();
  if (a.includes('merge')) return 'merge';
  if (a.includes('subagent')) return 'accountTree';
  if (a.includes('toolgrant')) return 'construction';
  return null;
}

/** Audit-log 30px icon tiles: blue for edits, green for creates/merges, grey for system, red for deletes. */
export const TONE_TILE: Record<string, string> = {
  danger: 'bg-danger-soft text-danger',
  success: 'bg-success-soft text-success',
  primary: 'bg-primary-soft text-primary',
  neutral: 'bg-sidebar text-ink-2'
};

export const RANGES = [
  { key: '1d', label: 'Last 24 hours', ms: 864e5 },
  { key: '7d', label: 'Last 7 days', ms: 7 * 864e5 },
  { key: '30d', label: 'Last 30 days', ms: 30 * 864e5 },
  { key: 'all', label: 'Any time', ms: Infinity }
] as const;
export type RangeKey = (typeof RANGES)[number]['key'];
export const RANGE_KEYS = RANGES.map((r) => r.key);

/** Rows fetched per filter combination (the backend caps at 1000). */
export const FETCH_LIMIT = 500;

export function initials(name: string) {
  const parts = name.split(/[\s@._-]+/).filter(Boolean);
  return ((parts[0]?.[0] ?? '?') + (parts[1]?.[0] ?? '')).toUpperCase();
}

export const FILTER_BTN =
  'border-border bg-card text-ink-2 hover:bg-hover-wash inline-flex h-[34px] items-center gap-1.5 rounded-button border px-3 text-body';
export const FILTER_BTN_ACTIVE =
  'border-primary-border bg-primary-softer text-primary-text inline-flex h-[34px] items-center gap-1.5 rounded-button border px-3 text-body font-medium';

export function asRecord(v: unknown): Record<string, unknown> | null {
  return v && typeof v === 'object' && !Array.isArray(v) ? (v as Record<string, unknown>) : null;
}

export function entityLabel(e: AuditLogEntry): string | null {
  if (e.entityLabel) return e.entityLabel;
  for (const snap of [asRecord(e.after), asRecord(e.before)]) {
    const label =
      snap?.name ?? snap?.slug ?? snap?.key ?? snap?.modelName ?? snap?.childName ?? snap?.url;
    if (typeof label === 'string' && label) return label;
  }
  return e.entityId ? e.entityId.slice(0, 8) : null;
}

export type EnvInfo = { name: string; isDefault: boolean; projectName: string };

export function envIdOf(e: AuditLogEntry): string | null {
  if (e.environmentId) return e.environmentId;
  for (const snap of [asRecord(e.after), asRecord(e.before)]) {
    if (typeof snap?.environmentId === 'string') return snap.environmentId;
  }
  return null;
}

export type Me = { id: string | null; name: string | null; email: string | null } | undefined;

/** The signed-in user's own entries read by name ("Dev User"); everyone else by email; agents by name. */
export function actorName(e: AuditLogEntry, me?: Me) {
  if (me?.name && ((me.id && e.actorId === me.id) || (me.email && e.actorEmail === me.email)))
    return me.name;
  if (e.actorEmail) return e.actorEmail;
  if (e.actorLabel) return e.actorLabel;
  if (e.actorType === 'SYSTEM') return 'System';
  if (e.actorType === 'GITHUB') return 'GitHub';
  if (e.actorType === 'AGENT') return `Agent ${e.actorId.slice(0, 8)}`;
  return e.actorId;
}

/** The row's sentence, minus the actor: "updated webhook order-events". */
export function describe(e: AuditLogEntry): { verb: string; noun: string; label: string | null } {
  // A merge's entity is the TARGET environment: "merged into environment main".
  const isEnvMerge =
    e.entityType.toLowerCase() === 'environment' && /(^|\.)merged?$/i.test(e.action);
  return {
    verb: isEnvMerge ? 'merged into' : verbOf(e.action),
    noun: entityNoun(e.entityType),
    label: entityLabel(e)
  };
}

export function sentence(e: AuditLogEntry, me?: Me) {
  const d = describe(e);
  return [actorName(e, me), d.verb, d.noun, d.label].filter(Boolean).join(' ');
}

export function dayLabel(iso: string) {
  const d = new Date(iso);
  const today = new Date();
  const yesterday = new Date();
  yesterday.setDate(today.getDate() - 1);
  if (d.toDateString() === today.toDateString()) return 'Today';
  if (d.toDateString() === yesterday.toDateString()) return 'Yesterday';
  return d.toLocaleDateString(undefined, { weekday: 'long', month: 'short', day: 'numeric' });
}

export function fmt(v: unknown) {
  if (v === undefined) return '—';
  return typeof v === 'string' ? v : JSON.stringify(v);
}

/** Audit-log timestamp format: "Nov 25, 2026 · 2:33:22 PM". */
export function whenLabel(iso: string) {
  const d = new Date(iso);
  return `${d.toLocaleDateString(undefined, { month: 'short', day: 'numeric', year: 'numeric' })} · ${d.toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit', second: '2-digit' })}`;
}

/** Top-level fields that differ between the before/after snapshots. */
export function changedFields(e: AuditLogEntry): string[] {
  const before = asRecord(e.before);
  const after = asRecord(e.after);
  if (!before || !after) return [];
  const keys = [...new Set([...Object.keys(before), ...Object.keys(after)])];
  return keys.filter((k) => JSON.stringify(before[k]) !== JSON.stringify(after[k]));
}

/** Case- and spacing-insensitive "contains": `api key` matches `API key` and `apiKey`. */
export function matches(haystack: string, needle: string) {
  const h = haystack.toLowerCase();
  return h.includes(needle) || h.replace(/[\s_.-]+/g, '').includes(needle.replace(/[\s_.-]+/g, ''));
}

export const csvCell = (v: unknown) => `"${String(v ?? '').replace(/"/g, '""')}"`;

export function exportCsv(entries: AuditLogEntry[], me: Me, envIndex: Map<string, EnvInfo>) {
  const header = [
    'occurredAt',
    'actorType',
    'actor',
    'event',
    'summary',
    'entityType',
    'entity',
    'entityId',
    'project',
    'environment',
    'gitCommitSha',
    'rawAction'
  ];
  const lines = entries.map((e) => {
    const env = envIndex.get(envIdOf(e) ?? '');
    return [
      e.occurredAt,
      e.actorType,
      actorName(e, me),
      canonicalEvent(e),
      sentence(e, me),
      entityNoun(e.entityType),
      entityLabel(e),
      e.entityId,
      env?.projectName,
      env?.name,
      e.gitCommitSha,
      e.action
    ]
      .map(csvCell)
      .join(',');
  });
  const blob = new Blob([[header.join(','), ...lines].join('\n')], { type: 'text/csv' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = 'audit-log.csv';
  a.click();
  URL.revokeObjectURL(url);
}
