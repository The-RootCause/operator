import type { Environment } from '@/types/platform';
import type { MetadataField, MetadataFieldType, Similarity, VectorDbField, VectorTestResult } from '../../types';

export const SIMILARITY_LABELS: Record<Similarity, string> = {
  COSINE: 'Cosine',
  DOT_PRODUCT: 'Dot product',
  EUCLIDEAN: 'Euclidean'
};

export const METADATA_TYPES: MetadataFieldType[] = ['TEXT', 'KEYWORD', 'DATE', 'NUMBER', 'BOOLEAN'];

/** Sensible starting schema for help-center style content. */
export const DEFAULT_METADATA_FIELDS: MetadataField[] = [
  { name: 'source_url', type: 'TEXT', filterable: false },
  { name: 'locale', type: 'KEYWORD', filterable: true },
  { name: 'updated_at', type: 'DATE', filterable: true }
];

export function slugify(s: string) {
  return s
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '');
}

/**
 * The per-environment suffix, exactly as the backend builds it (`VectorDatabaseNaming.collection`):
 * the environment's git BRANCH name, with anything outside `[A-Za-z0-9_-]` collapsed to `-` —
 * never the display name ("QA Env" showed as `…__QA Env`, a name no store would accept).
 * The provider's own case/charset rules are applied server-side afterwards, so this is only the
 * placeholder shown until `GET …/catalog/{provider}/collection-names` answers with the real names.
 */
export function envSuffix(env: Pick<Environment, 'name'> & { branchName?: string | null }) {
  return (env.branchName || env.name).replace(/[^A-Za-z0-9_-]+/g, '-');
}

/** `support-help-center` + `main` → `support-help-center__main` (contract §3). */
export function collectionFor(collection: string, env: Pick<Environment, 'name'> & { branchName?: string | null }) {
  return `${collection}__${envSuffix(env)}`;
}

/** Index chip: keep the tail, `…center__main`. */
export function shortCollection(collection: string, env: Pick<Environment, 'name'> & { branchName?: string | null }) {
  const tail = collection.length > 10 ? `…${collection.slice(-6)}` : collection;
  return `${tail}__${envSuffix(env)}`;
}

/** Chip text for a backend-computed name: keep the tail (`…center-main`), full name in the title. */
export function shortName(name: string) {
  return name.length > 24 ? `…${name.slice(-20)}` : name;
}

/** A collection name has at least one letter or digit (`-`, `_` alone or blank isn't a name). */
export function collectionNameValid(name: string) {
  return /[A-Za-z0-9]/.test(name.trim());
}

/** Hostname out of a URL / JDBC URL / bare host (`https://acme-eu.qdrant.io` → `acme-eu.qdrant.io`). */
export function hostOf(value: string | undefined) {
  if (!value) return null;
  const v = value.trim();
  const m = v.match(/\/\/(?:[^@/]*@)?([^/:?#]+)/);
  if (m) return m[1];
  return v.split(/[/:?#]/)[0] || null;
}

/** The first url/text field that carries a host (cluster URL, index host, JDBC URL). */
export function primaryHost(fields: VectorDbField[], values: Record<string, string>) {
  for (const f of fields) {
    if (f.type !== 'url' && f.type !== 'text') continue;
    const h = hostOf(values[f.key]);
    if (h && h.includes('.')) return h;
  }
  for (const f of fields) {
    const h = hostOf(values[f.key]);
    if (h) return h;
  }
  return null;
}

/**
 * Step 1 summary ("Qdrant Cloud · eu-west"): a provider-hosted cluster reads as "<Provider> Cloud",
 * anything else as its host; select values (region, …) follow.
 */
export function connectionSummary(providerLabel: string, provider: string, fields: VectorDbField[], values: Record<string, string>) {
  const host = primaryHost(fields, values);
  const brand = provider.toLowerCase().replace(/_/g, '');
  // provider-hosted = the provider's name in the domain part (`acme-eu.qdrant.io`), not a bare
  // service host like `qdrant` (Docker) or `qdrant.internal`.
  const domain = host ? host.toLowerCase().split('.').slice(1).join('.') : '';
  const where = host ? (domain.includes(brand) && domain.includes('.') ? `${providerLabel} Cloud` : host) : null;
  const selects = fields
    .filter((f) => f.type === 'select' && values[f.key])
    .map((f) => f.options?.find((o) => o.value === values[f.key])?.label ?? values[f.key]);
  return [where, ...selects].filter(Boolean).join(' · ');
}

/** Feature environments get the brand chip (e.g. `…center__feature-refunds`). */
export function isFeatureEnv(e: Environment) {
  return !e.isDefault && !e.isProtected && e.name !== 'staging' && e.name !== 'production' && e.name !== 'prod';
}

export function errorMessage(e: unknown, fallback = 'Something went wrong.') {
  if (!e) return fallback;
  if (typeof e === 'string') return e;
  const m = (e as { message?: unknown; detail?: unknown }).message ?? (e as { detail?: unknown }).detail;
  return typeof m === 'string' && m ? m : fallback;
}

/** Replace one environment's results / problems in a full run with a single-env retry's. */
export function mergeRetry(prev: VectorTestResult, retry: VectorTestResult, envIds: string[]): VectorTestResult {
  const steps = prev.steps.map((s) => {
    const r = retry.steps.find((x) => x.key === s.key) ?? retry.steps.find((x) => x.label === s.label);
    if (!r) return s;
    const results = { ...s.results };
    for (const id of envIds) if (r.results[id]) results[id] = r.results[id];
    return { ...s, results };
  });
  const problems = [
    ...prev.problems.filter((p) => !envIds.includes(p.environmentId)),
    ...retry.problems.filter((p) => envIds.includes(p.environmentId))
  ];
  return {
    ...prev,
    testRunId: retry.testRunId,
    steps,
    problems,
    failedChecks: problems.length,
    passed: problems.length === 0
  };
}
