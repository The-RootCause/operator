// Mirrors the backend observability (OTLP export) contract — docs/integrations-contract.md §6:
// `GET /api/v1/observability/presets` and `/api/v1/projects/{projectId}/observability-destinations`
// (summary, write body, draft test + saved test result).

export type OtlpProtocol = 'http/protobuf' | 'grpc';

/** Raw header hint (V9_1); the wizard renders `fields` instead, the generic preset a header editor. */
export interface ObservabilityPresetHeader {
  name: string;
  placeholder: string;
  required: boolean;
}

export interface ObservabilityPresetRegion {
  id: string;
  label: string;
  endpoint: string;
}

export type PresetFieldKind = 'secret' | 'text' | 'select';

/** A labelled credential field; the server builds the vendor headers from these (contract §6 table). */
export interface ObservabilityPresetField {
  key: string;
  label: string;
  kind: PresetFieldKind;
  required: boolean;
  placeholder?: string | null;
  help?: string | null;
  options?: { value: string; label: string }[] | null;
  defaultValue?: string | null;
}

export interface ObservabilityPreset {
  /** braintrust | phoenix | arize | langfuse | honeycomb | datadog | otlp */
  id: string;
  label: string;
  tagline?: string | null;
  defaultEndpoint: string;
  defaultProtocol: OtlpProtocol;
  supportedProtocols: OtlpProtocol[];
  headers: ObservabilityPresetHeader[];
  docsUrl: string;
  /** Empty when the vendor has none; the first is the default. */
  regions?: ObservabilityPresetRegion[] | null;
  fields?: ObservabilityPresetField[] | null;
  /** Generic OTLP: a key/value header editor instead of labelled fields. */
  freeHeaders?: boolean | null;
}

export interface ObservabilityLastTest {
  status: 'PASSED' | 'FAILED';
  at: string;
  httpStatus: number | null;
  message: string | null;
}

export interface ObservabilityDestination {
  id: string;
  projectId: string;
  name: string;
  preset: string;
  endpoint: string;
  protocol: OtlpProtocol;
  /** Header values are write-only; only whether each one is set comes back. */
  headers: { name: string; set: boolean }[];
  enabled: boolean;
  captureContent: boolean;
  region?: string | null;
  /** Non-secret field values only. */
  fields?: Record<string, string> | null;
  /** Secret field keys whose header is stored ("set"). */
  secretFieldsSet?: string[] | null;
  /** Empty = every environment. */
  environmentIds?: string[] | null;
  lastTest?: ObservabilityLastTest | null;
  createdAt: string;
  updatedAt: string;
}

export interface ObservabilityDestinationInput {
  name?: string;
  preset?: string;
  /** Blank → the region's / preset's default endpoint. */
  endpoint?: string;
  protocol?: OtlpProtocol;
  region?: string | null;
  /**
   * Labelled field values. Text/select: the value is stored (blank clears). Secret: a non-empty
   * value sets it; absent / '' keeps the stored one.
   */
  fields?: Record<string, string>;
  /**
   * Generic OTLP only. Omitted → keep every header. Given: a non-empty value sets/replaces that
   * header, `''` removes it, names not mentioned are kept. See `../lib/headers-patch.ts`.
   */
  headers?: Record<string, string>;
  enabled?: boolean;
  captureContent?: boolean;
  /** [] = every environment. */
  environmentIds?: string[];
  /** A passing draft-test run (required on create and on connection-affecting updates). */
  testRunId?: string | null;
}

export interface ObservabilityDraftTestInput extends ObservabilityDestinationInput {
  /** Manage mode: the server fills in stored secrets / headers the body doesn't replace. */
  destinationId?: string | null;
}

export type ObservabilityTestKind =
  | 'ok'
  | 'unauthorized'
  | 'forbidden'
  | 'not_found'
  | 'connection_refused'
  | 'tls'
  | 'timeout'
  | 'dns'
  | 'blocked'
  | 'http_error'
  | 'error';

export interface ObservabilityTestResult {
  /** Draft test only (null for a saved destination's test). */
  testRunId: string | null;
  ok: boolean;
  httpStatus: number | null;
  latencyMs: number;
  message: string;
  details?: {
    kind?: ObservabilityTestKind | null;
    hint?: string | null;
    endpoint?: string | null;
    protocol?: string | null;
    spanName?: string | null;
    traceId?: string | null;
    lookIn?: { text: string; url: string | null } | null;
  } | null;
}
