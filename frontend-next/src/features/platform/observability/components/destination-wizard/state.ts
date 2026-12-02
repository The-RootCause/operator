/**
 * Observability destination wizard state (Destination → Credentials → Data → Test) and its pure
 * helpers (validation, request body, friendly test messages, attribute sample). One object, owned by
 * `DestinationWizard`, survives step navigation. Anything the draft test covers (endpoint, region,
 * protocol, credentials / headers) clears a passed test: Save stays locked until it's re-run
 * (contract §6, "nothing is saved until the test passes").
 */

import type {
  ObservabilityDestination,
  ObservabilityDestinationInput,
  ObservabilityPreset,
  ObservabilityPresetField,
  ObservabilityPresetRegion,
  ObservabilityTestKind,
  ObservabilityTestResult,
  OtlpProtocol
} from '../../api/types';
import { buildHeadersPatch, type HeaderRow } from '../../lib/headers-patch';

export const STEP_DESTINATION = 0;
export const STEP_CREDENTIALS = 1;
export const STEP_DATA = 2;
export const STEP_TEST = 3;

export const NOTHING_SAVED = 'Nothing is saved until the test passes';

export const PROTOCOL_LABEL: Record<OtlpProtocol, string> = { 'http/protobuf': 'HTTP/protobuf', grpc: 'gRPC' };

/* ---------------------------------------------------------------------------------------------
 * Preset field specs — the backend's `fields`/`regions` (contract §6) win; these mirror that
 * table so the wizard still renders labelled fields against a backend that predates them.
 * ------------------------------------------------------------------------------------------- */

const FALLBACK_FIELDS: Record<string, ObservabilityPresetField[]> = {
  braintrust: [
    { key: 'apiKey', label: 'API key', kind: 'secret', required: true, placeholder: 'sk-…', help: 'Braintrust → Settings → API keys.' },
    {
      key: 'parentKind',
      label: 'Log to',
      kind: 'select',
      required: true,
      options: [
        { value: 'project_name', label: 'Project name' },
        { value: 'project_id', label: 'Project ID' }
      ],
      defaultValue: 'project_name'
    },
    { key: 'parent', label: 'Project', kind: 'text', required: true, placeholder: 'support-bot', help: 'Sent as x-bt-parent. A project name is created if it doesn’t exist.' }
  ],
  phoenix: [
    { key: 'apiKey', label: 'API key', kind: 'secret', required: false, placeholder: 'Only when auth is on', help: 'Leave empty for a Phoenix without authentication.' },
    { key: 'projectName', label: 'Project name', kind: 'text', required: false, placeholder: 'Defaults to this project’s name' }
  ],
  arize: [
    { key: 'spaceId', label: 'Space ID', kind: 'text', required: true, placeholder: 'U3BhY2U6…', help: 'Arize AX → Space settings.' },
    { key: 'apiKey', label: 'API key', kind: 'secret', required: true, placeholder: 'ak-…' },
    { key: 'projectName', label: 'Project name', kind: 'text', required: false, placeholder: 'Defaults to this project’s name' }
  ],
  langfuse: [
    { key: 'publicKey', label: 'Public key', kind: 'text', required: true, placeholder: 'pk-lf-…' },
    { key: 'secretKey', label: 'Secret key', kind: 'secret', required: true, placeholder: 'sk-lf-…', help: 'Langfuse → Project settings → API keys. Sent as Basic auth.' }
  ],
  honeycomb: [
    { key: 'apiKey', label: 'API key', kind: 'secret', required: true, placeholder: 'Ingest key', help: 'Honeycomb → Environment settings → API keys.' },
    { key: 'dataset', label: 'Dataset', kind: 'text', required: false, placeholder: 'Classic environments only' }
  ],
  datadog: [
    { key: 'apiKey', label: 'API key', kind: 'secret', required: false, placeholder: 'Agentless intake only', help: 'Leave empty when sending to a Datadog Agent or Collector.' },
    {
      key: 'product',
      label: 'Send to',
      kind: 'select',
      required: true,
      options: [
        { value: 'llmobs', label: 'LLM Observability' },
        { value: 'apm', label: 'APM traces' }
      ],
      defaultValue: 'llmobs'
    }
  ],
  otlp: []
};

const FALLBACK_REGIONS: Record<string, ObservabilityPresetRegion[]> = {
  honeycomb: [
    { id: 'us', label: 'US', endpoint: 'https://api.honeycomb.io/v1/traces' },
    { id: 'eu', label: 'EU', endpoint: 'https://api.eu1.honeycomb.io/v1/traces' }
  ],
  langfuse: [
    { id: 'eu', label: 'EU', endpoint: 'https://cloud.langfuse.com/api/public/otel/v1/traces' },
    { id: 'us', label: 'US', endpoint: 'https://us.cloud.langfuse.com/api/public/otel/v1/traces' }
  ]
};

export function presetFields(preset: ObservabilityPreset): ObservabilityPresetField[] {
  return preset.fields ?? FALLBACK_FIELDS[preset.id] ?? [];
}

export function presetRegions(preset: ObservabilityPreset): ObservabilityPresetRegion[] {
  return preset.regions ?? FALLBACK_REGIONS[preset.id] ?? [];
}

export function usesFreeHeaders(preset: ObservabilityPreset) {
  return preset.freeHeaders ?? preset.id === 'otlp';
}

/** Endpoint a region (or the preset) defaults to. */
export function defaultEndpointFor(preset: ObservabilityPreset, regionId: string | null) {
  return presetRegions(preset).find((r) => r.id === regionId)?.endpoint ?? preset.defaultEndpoint;
}

/* ---------------------------------------------------------------------------------------------
 * State
 * ------------------------------------------------------------------------------------------- */

export interface DestinationWizardState {
  current: number;
  furthest: number;
  name: string;
  endpoint: string;
  region: string | null;
  protocol: OtlpProtocol;
  /** Text/select values, plus secret values the user typed (never prefilled). */
  fields: Record<string, string>;
  /** Manage mode: secret keys already stored ("set"). */
  secretsSet: string[];
  /** Manage mode: stored secrets the user chose to replace (input shown). */
  replacing: string[];
  /** Generic OTLP header editor rows. */
  headerRows: HeaderRow[];
  existingHeaderNames: string[];
  captureContent: boolean;
  enabled: boolean;
  /** [] = every environment. */
  environmentIds: string[];
  test: ObservabilityTestResult | null;
  testError: string | null;
  /** 409 `test_required`, or "run it before saving". */
  testNotice: string | null;
  saveError: string | null;
  dirty: boolean;
}

let rowSeq = 0;
export const newRowKey = () => `row-${++rowSeq}`;
export const emptyRow = (name = ''): HeaderRow => ({ key: newRowKey(), name, value: '', existing: false, action: 'keep' });

export function initialState(preset: ObservabilityPreset): DestinationWizardState {
  const regions = presetRegions(preset);
  const region = regions[0]?.id ?? null;
  const fields: Record<string, string> = {};
  for (const f of presetFields(preset)) if (f.defaultValue) fields[f.key] = f.defaultValue;
  return {
    current: STEP_DESTINATION,
    furthest: STEP_DESTINATION,
    name: preset.label,
    endpoint: defaultEndpointFor(preset, region),
    region,
    protocol: preset.defaultProtocol,
    fields,
    secretsSet: [],
    replacing: [],
    headerRows: [],
    existingHeaderNames: [],
    captureContent: true,
    enabled: true,
    environmentIds: [],
    test: null,
    testError: null,
    testNotice: null,
    saveError: null,
    dirty: false
  };
}

/** Manage mode: everything prefilled from the saved destination (secrets as "set", never values). */
export function fromDestination(d: ObservabilityDestination, preset: ObservabilityPreset): DestinationWizardState {
  const base = initialState(preset);
  const free = usesFreeHeaders(preset);
  const headerNames = d.headers.map((h) => h.name);
  return {
    ...base,
    furthest: STEP_TEST,
    name: d.name,
    endpoint: d.endpoint,
    region: d.region ?? (presetRegions(preset).find((r) => r.endpoint === d.endpoint)?.id ?? null),
    protocol: d.protocol,
    fields: { ...base.fields, ...d.fields },
    secretsSet: d.secretFieldsSet ?? [],
    headerRows: free ? headerNames.map((name) => ({ key: newRowKey(), name, value: '', existing: true, action: 'keep' as const })) : [],
    existingHeaderNames: headerNames,
    captureContent: d.captureContent,
    enabled: d.enabled,
    environmentIds: d.environmentIds ?? []
  };
}

/** Clears a test result and pulls `furthest` back so Save needs a fresh run. */
export function invalidateTest(s: DestinationWizardState): Partial<DestinationWizardState> {
  return { test: null, testError: null, furthest: Math.min(s.furthest, Math.max(s.current, STEP_TEST)) };
}

/* ---------------------------------------------------------------------------------------------
 * Validation
 * ------------------------------------------------------------------------------------------- */

export function endpointError(endpoint: string, protocol: OtlpProtocol): string | null {
  const v = endpoint.trim();
  if (!v) return 'Enter the OTLP endpoint.';
  let url: URL;
  try {
    url = new URL(v);
  } catch {
    return 'Enter a full URL, e.g. https://collector.example.com/v1/traces.';
  }
  if (url.protocol !== 'http:' && url.protocol !== 'https:') return 'Use an http:// or https:// URL.';
  if (url.username || url.password) return 'Put credentials in the Credentials step, not in the URL.';
  if (protocol === 'grpc' && url.pathname !== '/' && url.pathname !== '') return 'gRPC endpoints are scheme://host:port, without a path.';
  return null;
}

/** A soft hint (not blocking): OTLP/HTTP trace endpoints almost always end in /v1/traces. */
export function endpointHint(endpoint: string, protocol: OtlpProtocol): string | null {
  if (protocol !== 'http/protobuf' || endpointError(endpoint, protocol)) return null;
  return new URL(endpoint.trim()).pathname.endsWith('/v1/traces') ? null : 'OTLP/HTTP trace endpoints usually end in /v1/traces.';
}

export function nameError(name: string): string | null {
  if (!name.trim()) return 'Enter a name.';
  if (name.trim().length > 128) return 'At most 128 characters.';
  return null;
}

export function destinationErrors(s: Pick<DestinationWizardState, 'name' | 'endpoint' | 'protocol'>) {
  const errors: Record<string, string> = {};
  const n = nameError(s.name);
  if (n) errors.name = n;
  const e = endpointError(s.endpoint, s.protocol);
  if (e) errors.endpoint = e;
  return errors;
}

/** Whether a secret field has a value: typed now, or stored and not being replaced. */
export function secretProvided(s: Pick<DestinationWizardState, 'fields' | 'secretsSet' | 'replacing'>, key: string) {
  if ((s.fields[key] ?? '').trim()) return true;
  return s.secretsSet.includes(key) && !s.replacing.includes(key);
}

const HEADER_NAME = /^[!#$%&'*+\-.^_`|~0-9A-Za-z]+$/;

export function credentialErrors(
  preset: ObservabilityPreset,
  s: Pick<DestinationWizardState, 'fields' | 'secretsSet' | 'replacing' | 'headerRows'>
): Record<string, string> {
  const errors: Record<string, string> = {};
  for (const f of presetFields(preset)) {
    if (!f.required) continue;
    const ok = f.kind === 'secret' ? secretProvided(s, f.key) : !!(s.fields[f.key] ?? '').trim();
    if (!ok) errors[f.key] = `${f.label} is required.`;
  }
  if (usesFreeHeaders(preset)) {
    const seen = new Set<string>();
    for (const row of s.headerRows) {
      const name = row.name.trim();
      if (!name) {
        if (!row.existing && row.value) errors[`header:${row.key}`] = 'Enter the header name.';
        continue;
      }
      if (!HEADER_NAME.test(name)) errors[`header:${row.key}`] = 'Letters, digits and !#$%&\'*+-.^_`|~ only.';
      else if (seen.has(name.toLowerCase())) errors[`header:${row.key}`] = `${name} is listed twice.`;
      else if (!row.existing && !row.value) errors[`header:${row.key}`] = 'Enter a value, or remove the row.';
      seen.add(name.toLowerCase());
    }
  }
  return errors;
}

/* ---------------------------------------------------------------------------------------------
 * Request body
 * ------------------------------------------------------------------------------------------- */

/**
 * The create / update / draft-test body. Text and select values are always sent; a secret only
 * when typed (absent = keep the stored one). Generic OTLP sends the header patch instead.
 */
export function buildInput(s: DestinationWizardState, preset: ObservabilityPreset): ObservabilityDestinationInput {
  const fields: Record<string, string> = {};
  for (const f of presetFields(preset)) {
    const v = (s.fields[f.key] ?? '').trim();
    if (f.kind === 'secret') {
      if (v) fields[f.key] = v;
    } else fields[f.key] = v;
  }
  const input: ObservabilityDestinationInput = {
    name: s.name.trim(),
    preset: preset.id,
    endpoint: s.endpoint.trim(),
    protocol: s.protocol,
    region: s.region,
    enabled: s.enabled,
    captureContent: s.captureContent,
    environmentIds: s.environmentIds,
    testRunId: s.test?.ok ? s.test.testRunId : null
  };
  if (presetFields(preset).length) input.fields = fields;
  if (usesFreeHeaders(preset)) {
    const patch = buildHeadersPatch(s.existingHeaderNames, s.headerRows);
    if (patch) input.headers = patch;
  }
  return input;
}

/* ---------------------------------------------------------------------------------------------
 * Test result → friendly copy
 * ------------------------------------------------------------------------------------------- */

/** `details.kind` when the server sent one, else derived from the status / message. */
export function resultKind(r: Pick<ObservabilityTestResult, 'ok' | 'httpStatus' | 'message' | 'details'>): ObservabilityTestKind {
  if (r.details?.kind) return r.details.kind;
  if (r.ok) return 'ok';
  if (r.httpStatus === 401) return 'unauthorized';
  if (r.httpStatus === 403) return 'forbidden';
  if (r.httpStatus === 404) return 'not_found';
  if (r.httpStatus != null) return 'http_error';
  const m = (r.message ?? '').toLowerCase();
  if (m.includes('refused') && m.includes('endpoint')) return 'blocked';
  if (m.includes('connectexception') || m.includes('connection refused')) return 'connection_refused';
  if (m.includes('ssl') || m.includes('tls') || m.includes('certificate')) return 'tls';
  if (m.includes('timed out') || m.includes('timeout')) return 'timeout';
  if (m.includes('could not be resolved') || m.includes('unknown host')) return 'dns';
  return 'error';
}

const KIND_TITLE: Record<ObservabilityTestKind, string> = {
  ok: 'Test span accepted',
  unauthorized: 'The key was rejected',
  forbidden: 'The key isn’t allowed to write here',
  not_found: 'Nothing answered at that path',
  connection_refused: 'Connection refused',
  tls: 'The TLS handshake failed',
  timeout: 'No answer in time',
  dns: 'The host couldn’t be found',
  blocked: 'This endpoint isn’t allowed',
  http_error: 'The endpoint returned an error',
  error: 'The test couldn’t run'
};

/** What to do next, when the server didn't send a `hint` of its own. */
function fallbackHint(kind: ObservabilityTestKind, presetLabel: string): string {
  switch (kind) {
    case 'ok':
      return `${presetLabel} accepted one test span.`;
    case 'unauthorized':
      return presetLabel === 'Langfuse'
        ? 'Check the public / secret key pair and that the region matches your Langfuse project.'
        : `Check the ${presetLabel} API key in the Credentials step.`;
    case 'forbidden':
      return 'The key is valid, but it can’t write traces to this project, space or dataset. Check its permissions.';
    case 'not_found':
      return 'Check the endpoint. OTLP/HTTP trace endpoints usually end in /v1/traces.';
    case 'connection_refused':
      return 'Nothing accepted the connection. Is the collector running, and reachable from the backend server (not just from your browser)?';
    case 'tls':
      return 'The certificate isn’t trusted, or the port doesn’t speak HTTPS. For a local collector, try http://.';
    case 'timeout':
      return 'The endpoint didn’t answer within 10 seconds. Check the host, port and any firewall in between.';
    case 'dns':
      return 'The backend couldn’t resolve the host name. Check the spelling, or use a name the backend can resolve.';
    case 'blocked':
      return 'Private, loopback and Docker-internal addresses are blocked unless PLATFORM_OBSERVABILITY_ALLOW_PRIVATE_TARGETS=true is set on the backend.';
    case 'http_error':
      return 'Check the endpoint and credentials, then run the test again.';
    default:
      return 'Something went wrong before the span was sent. Check the settings and run the test again.';
  }
}

export function friendlyResult(r: ObservabilityTestResult, presetLabel: string) {
  const kind = resultKind(r);
  const status = r.httpStatus != null ? ` (HTTP ${r.httpStatus})` : '';
  return {
    kind,
    title: kind === 'http_error' ? `The endpoint returned HTTP ${r.httpStatus ?? '?'}` : `${KIND_TITLE[kind]}${kind === 'ok' ? '' : status}`,
    hint: r.details?.hint || fallbackHint(kind, presetLabel)
  };
}

/** Which step a failed test points back to. */
export function fixStepFor(kind: ObservabilityTestKind): number | null {
  if (kind === 'unauthorized' || kind === 'forbidden') return STEP_CREDENTIALS;
  if (kind === 'ok' || kind === 'error' || kind === 'http_error') return null;
  return STEP_DESTINATION;
}

/* ---------------------------------------------------------------------------------------------
 * Data step: what a span carries (OpenInference keys; content keys = `isContentKey` in the backend)
 * ------------------------------------------------------------------------------------------- */

export interface SampleAttribute {
  key: string;
  example: string;
  content: boolean;
}

export const SAMPLE_ATTRIBUTES: SampleAttribute[] = [
  { key: 'openinference.span.kind', example: 'LLM', content: false },
  { key: 'llm.model_name', example: 'gpt-4o-mini', content: false },
  { key: 'llm.provider', example: 'openai', content: false },
  { key: 'llm.token_count.prompt', example: '412', content: false },
  { key: 'llm.token_count.completion', example: '86', content: false },
  { key: 'session.id', example: '<conversation id>', content: false },
  { key: 'agent.name', example: 'support-agent', content: false },
  { key: 'tool.name', example: 'lookup_order', content: false },
  { key: 'platform.environment_id', example: '<environment id>', content: false },
  { key: 'input.value', example: '“Where is my order?”', content: true },
  { key: 'llm.input_messages.0.message.content', example: 'system + user messages', content: true },
  { key: 'llm.output_messages.0.message.content', example: 'the model’s reply', content: true },
  { key: 'output.value', example: 'tool result / reply', content: true },
  { key: 'retrieval.documents.0.document.content', example: 'retrieved passages', content: true }
];

export function sampleAttributes(captureContent: boolean) {
  return SAMPLE_ATTRIBUTES.map((a) => ({ ...a, sent: captureContent || !a.content }));
}

export function errorMessage(e: unknown, fallback: string) {
  if (e && typeof e === 'object' && 'message' in e && typeof (e as { message: unknown }).message === 'string')
    return (e as { message: string }).message || fallback;
  return fallback;
}

/** Which wizard step owns a backend field name. */
export function stepForField(field: string): number {
  if (field === 'name' || field === 'endpoint' || field === 'protocol' || field === 'region' || field === 'preset') return STEP_DESTINATION;
  if (field.startsWith('fields') || field.startsWith('headers')) return STEP_CREDENTIALS;
  if (field === 'environmentIds' || field === 'captureContent') return STEP_DATA;
  return STEP_TEST;
}
