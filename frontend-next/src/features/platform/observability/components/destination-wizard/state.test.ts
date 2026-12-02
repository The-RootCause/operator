/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import type { ObservabilityDestination, ObservabilityPreset, ObservabilityTestResult } from '../../api/types';
import {
  STEP_CREDENTIALS,
  STEP_DESTINATION,
  STEP_TEST,
  buildInput,
  credentialErrors,
  defaultEndpointFor,
  destinationErrors,
  endpointError,
  endpointHint,
  fixStepFor,
  friendlyResult,
  fromDestination,
  initialState,
  invalidateTest,
  resultKind,
  sampleAttributes,
  secretProvided,
  stepForField
} from './state';

const preset = (id: string, extra: Partial<ObservabilityPreset> = {}): ObservabilityPreset => ({
  id,
  label: id === 'braintrust' ? 'Braintrust' : id === 'langfuse' ? 'Langfuse' : id,
  defaultEndpoint: id === 'braintrust' ? 'https://api.braintrust.dev/otel/v1/traces' : 'http://localhost:4318/v1/traces',
  defaultProtocol: 'http/protobuf',
  supportedProtocols: ['http/protobuf'],
  headers: [],
  docsUrl: '',
  ...extra
});

const BRAINTRUST = preset('braintrust');
const LANGFUSE = preset('langfuse', { defaultEndpoint: 'https://cloud.langfuse.com/api/public/otel/v1/traces' });
const OTLP = preset('otlp');

const passed: ObservabilityTestResult = { testRunId: 'run-1', ok: true, httpStatus: 200, latencyMs: 120, message: 'HTTP 200 OK' };

describe('initial state', () => {
  test('prefills the preset endpoint, name and select defaults', () => {
    const s = initialState(BRAINTRUST);
    expect(s.endpoint).toBe('https://api.braintrust.dev/otel/v1/traces');
    expect(s.name).toBe('Braintrust');
    expect(s.fields.parentKind).toBe('project_name');
    expect(s.captureContent).toBe(true);
    expect(s.environmentIds).toEqual([]);
  });

  test('a regional vendor starts on its first region, and a region sets the endpoint', () => {
    const s = initialState(LANGFUSE);
    expect(s.region).toBe('eu');
    expect(s.endpoint).toBe('https://cloud.langfuse.com/api/public/otel/v1/traces');
    expect(defaultEndpointFor(LANGFUSE, 'us')).toBe('https://us.cloud.langfuse.com/api/public/otel/v1/traces');
  });

  test('backend-provided fields win over the fallback table', () => {
    const custom = preset('braintrust', { fields: [{ key: 'token', label: 'Token', kind: 'secret', required: true }] });
    expect(credentialErrors(custom, initialState(custom))).toEqual({ token: 'Token is required.' });
  });
});

describe('destination validation', () => {
  test('endpoint must be an http(s) URL without credentials', () => {
    expect(endpointError('', 'http/protobuf')).toBe('Enter the OTLP endpoint.');
    expect(endpointError('collector:4318', 'http/protobuf')).not.toBeNull();
    expect(endpointError('ftp://x/v1/traces', 'http/protobuf')).toBe('Use an http:// or https:// URL.');
    expect(endpointError('https://u:p@x.io/v1/traces', 'http/protobuf')).toContain('Credentials');
    expect(endpointError('http://otel-phoenix-tmp:6006/v1/traces', 'http/protobuf')).toBeNull();
  });

  test('gRPC endpoints have no path; HTTP ones get a soft /v1/traces hint', () => {
    expect(endpointError('http://collector:4317', 'grpc')).toBeNull();
    expect(endpointError('http://collector:4317/v1/traces', 'grpc')).not.toBeNull();
    expect(endpointHint('https://x.io/otel', 'http/protobuf')).toContain('/v1/traces');
    expect(endpointHint('https://x.io/v1/traces', 'http/protobuf')).toBeNull();
  });

  test('name is required', () => {
    expect(destinationErrors({ name: ' ', endpoint: 'https://x.io/v1/traces', protocol: 'http/protobuf' })).toEqual({ name: 'Enter a name.' });
  });
});

describe('credentials', () => {
  test('Braintrust needs the API key and a project', () => {
    const s = initialState(BRAINTRUST);
    expect(Object.keys(credentialErrors(BRAINTRUST, s)).toSorted()).toEqual(['apiKey', 'parent']);
    const filled = { ...s, fields: { ...s.fields, apiKey: 'sk-1', parent: 'support-bot' } };
    expect(credentialErrors(BRAINTRUST, filled)).toEqual({});
  });

  test('manage: a stored secret counts as set until the user chooses Replace', () => {
    const s = { ...initialState(BRAINTRUST), fields: { parentKind: 'project_id', parent: 'p-1' }, secretsSet: ['apiKey'] };
    expect(secretProvided(s, 'apiKey')).toBe(true);
    expect(credentialErrors(BRAINTRUST, s)).toEqual({});
    const replacing = { ...s, replacing: ['apiKey'] };
    expect(secretProvided(replacing, 'apiKey')).toBe(false);
    expect(credentialErrors(BRAINTRUST, replacing).apiKey).toBeDefined();
  });

  test('generic OTLP header rows: bad names, duplicates and empty values are flagged', () => {
    const s = initialState(OTLP);
    const rows = [
      { key: 'a', name: 'Authorization', value: 'Bearer x', existing: false, action: 'keep' as const },
      { key: 'b', name: 'authorization', value: 'y', existing: false, action: 'keep' as const },
      { key: 'c', name: 'bad header', value: 'z', existing: false, action: 'keep' as const },
      { key: 'd', name: 'x-empty', value: '', existing: false, action: 'keep' as const }
    ];
    const errors = credentialErrors(OTLP, { ...s, headerRows: rows });
    expect(errors['header:a']).toBeUndefined();
    expect(errors['header:b']).toContain('twice');
    expect(errors['header:c']).toBeDefined();
    expect(errors['header:d']).toContain('value');
  });
});

describe('request body', () => {
  test('sends text/select values, typed secrets only, and the passing testRunId', () => {
    const s = { ...initialState(BRAINTRUST), fields: { parentKind: 'project_name', parent: ' support-bot ', apiKey: '' }, test: passed };
    const body = buildInput(s, BRAINTRUST);
    expect(body.fields).toEqual({ parentKind: 'project_name', parent: 'support-bot' });
    expect(body.testRunId).toBe('run-1');
    expect(body.headers).toBeUndefined();
    expect(body.preset).toBe('braintrust');
  });

  test('a failed test never yields a testRunId', () => {
    const s = { ...initialState(BRAINTRUST), test: { ...passed, ok: false, httpStatus: 401 } };
    expect(buildInput(s, BRAINTRUST).testRunId).toBeNull();
  });

  test('generic OTLP sends the header patch (existing kept rows are not sent)', () => {
    const s = {
      ...initialState(OTLP),
      existingHeaderNames: ['Authorization'],
      headerRows: [
        { key: 'a', name: 'Authorization', value: '', existing: true, action: 'keep' as const },
        { key: 'b', name: 'x-tenant', value: 'acme', existing: false, action: 'keep' as const }
      ]
    };
    const body = buildInput(s, OTLP);
    expect(body.headers).toEqual({ 'x-tenant': 'acme' });
    expect(body.fields).toBeUndefined();
  });
});

describe('manage mode prefill', () => {
  const saved: ObservabilityDestination = {
    id: 'd1',
    projectId: 'p1',
    name: 'Prod traces',
    preset: 'langfuse',
    endpoint: 'https://us.cloud.langfuse.com/api/public/otel/v1/traces',
    protocol: 'http/protobuf',
    headers: [{ name: 'Authorization', set: true }],
    enabled: false,
    captureContent: false,
    region: null,
    fields: { publicKey: 'pk-lf-1' },
    secretFieldsSet: ['secretKey'],
    environmentIds: ['e1'],
    lastTest: null,
    createdAt: '',
    updatedAt: ''
  };

  test('everything prefilled, secrets as set, region derived from the endpoint, all steps reachable', () => {
    const s = fromDestination(saved, LANGFUSE);
    expect(s.name).toBe('Prod traces');
    expect(s.region).toBe('us');
    expect(s.fields.publicKey).toBe('pk-lf-1');
    expect(s.fields.secretKey).toBeUndefined();
    expect(s.secretsSet).toEqual(['secretKey']);
    expect(s.captureContent).toBe(false);
    expect(s.enabled).toBe(false);
    expect(s.environmentIds).toEqual(['e1']);
    expect(s.furthest).toBe(STEP_TEST);
    expect(credentialErrors(LANGFUSE, s)).toEqual({});
  });

  test('editing makes the test stale', () => {
    const s = { ...fromDestination(saved, LANGFUSE), current: STEP_CREDENTIALS, test: passed };
    const next = { ...s, ...invalidateTest(s) };
    expect(next.test).toBeNull();
    expect(next.furthest).toBe(STEP_TEST);
    expect(buildInput(next, LANGFUSE).testRunId).toBeNull();
  });
});

describe('test result copy', () => {
  const r = (p: Partial<ObservabilityTestResult>): ObservabilityTestResult => ({ ...passed, ok: false, httpStatus: null, message: '', ...p });

  test('status codes map to bad key / wrong endpoint', () => {
    expect(resultKind(r({ httpStatus: 401 }))).toBe('unauthorized');
    expect(resultKind(r({ httpStatus: 403 }))).toBe('forbidden');
    expect(resultKind(r({ httpStatus: 404 }))).toBe('not_found');
    expect(resultKind(r({ httpStatus: 500 }))).toBe('http_error');
    expect(fixStepFor('unauthorized')).toBe(STEP_CREDENTIALS);
    expect(fixStepFor('not_found')).toBe(STEP_DESTINATION);
  });

  test('transport failures without details are recognised from the message', () => {
    expect(resultKind(r({ message: 'Connection failed (ConnectException).' }))).toBe('connection_refused');
    expect(resultKind(r({ message: 'Connection failed (SSLHandshakeException).' }))).toBe('tls');
    expect(resultKind(r({ message: 'Timed out after 10 s.' }))).toBe('timeout');
    expect(resultKind(r({ message: "The endpoint's host could not be resolved." }))).toBe('dns');
    expect(resultKind(r({ message: 'Endpoint refused: loopback addresses are blocked' }))).toBe('blocked');
  });

  test('the server kind and hint win; otherwise a preset-aware fallback', () => {
    const fromServer = friendlyResult(r({ httpStatus: 401, details: { kind: 'unauthorized', hint: 'Server hint.' } }), 'Braintrust');
    expect(fromServer.title).toBe('The key was rejected (HTTP 401)');
    expect(fromServer.hint).toBe('Server hint.');
    expect(friendlyResult(r({ httpStatus: 401 }), 'Langfuse').hint).toContain('public / secret key');
    expect(friendlyResult(passed, 'Braintrust').title).toBe('Test span accepted');
  });
});

describe('data step', () => {
  test('content attributes are only sent with capture content on', () => {
    const off = sampleAttributes(false);
    expect(off.find((a) => a.key === 'input.value')?.sent).toBe(false);
    expect(off.find((a) => a.key === 'llm.token_count.prompt')?.sent).toBe(true);
    expect(sampleAttributes(true).every((a) => a.sent)).toBe(true);
  });

  test('backend field errors land on the step that owns them', () => {
    expect(stepForField('endpoint')).toBe(STEP_DESTINATION);
    expect(stepForField('fields.apiKey')).toBe(STEP_CREDENTIALS);
    expect(stepForField('headers.Authorization')).toBe(STEP_CREDENTIALS);
  });
});
