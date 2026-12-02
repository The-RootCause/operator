import type { StaleSaveField } from '@/components/platform/stale-save-dialog';
import type { RunsWindow } from '../tool-runs-panel';
import {
  EMPTY_TOOL_FORM_VALUES,
  PARAM_TYPES,
  type ParamType,
  type ToolFormValues,
  type ToolParamBindingFormValue,
  type ToolParamRow
} from '../../schemas/tool';
import type {
  HttpImplementationBinding,
  JavascriptImplementationBinding,
  Tool,
  ToolParamBinding,
  ToolResponseMapping
} from '@/types/platform';

export type ToolTab = 'overview' | 'request' | 'parameters' | 'response' | 'runs' | 'access';

export const TOOL_TABS: ToolTab[] = [
  'overview',
  'request',
  'parameters',
  'response',
  'runs',
  'access'
];

/** Fields the stale-save dialog compares — exactly the save payload's keys (`SaveToolInput`). */
export const STALE_SAVE_FIELDS: StaleSaveField[] = [
  { key: 'description', label: 'Description' },
  { key: 'kind', label: 'Kind' },
  { key: 'triggerGuidance', label: 'When to use' },
  { key: 'jsonSchema', label: 'Parameters (JSON Schema)' },
  { key: 'paramBindings', label: 'Parameter sources' },
  { key: 'implementationBinding', label: 'Implementation' }
];

export const SECTION_FIELDS: Record<
  'Details' | 'Request' | 'Parameters',
  (keyof ToolFormValues)[]
> = {
  Details: ['name', 'description', 'kind', 'triggerGuidance'],
  Request: [
    'httpMethod',
    'httpUrl',
    'httpHeaders',
    'httpBodyType',
    'httpBodyContentType',
    'httpBody',
    'httpFormBody',
    'httpResponseMapping',
    'jsCode'
  ],
  Parameters: ['params', 'paramBindings', 'jsonSchemaText', 'useAdvancedSchema']
};

/** Non-HTTP/JS kinds have no binding editor — their binding is carried through untouched. */
export function toolPassthroughBinding(tool: Tool): Record<string, unknown> | undefined {
  return tool.kind === 'HTTP' || tool.kind === 'JAVASCRIPT'
    ? undefined
    : tool.implementationBinding;
}

/** A loaded tool → the editor's form values (also used to normalize the stale-save comparison). */
export function toolToFormValues(tool: Tool): ToolFormValues {
  return {
    ...EMPTY_TOOL_FORM_VALUES,
    name: tool.slug,
    description: tool.description,
    kind: tool.kind,
    jsonSchemaText: JSON.stringify(tool.jsonSchema, null, 2),
    params: schemaToParamRows(tool.jsonSchema),
    paramBindings: paramBindingsToFormValues(tool.paramBindings),
    triggerGuidance: tool.triggerGuidance ?? '',
    ...(tool.kind === 'HTTP' ? readHttpBinding(tool.implementationBinding) : {}),
    ...(tool.kind === 'JAVASCRIPT' ? readJavascriptBinding(tool.implementationBinding) : {})
  };
}

/** Form values → the wire fields a save writes (everything but `baseCommitSha`). */
export function toolSavePayload(
  value: ToolFormValues,
  passthroughBinding: Record<string, unknown> | undefined
) {
  const jsonSchema = value.useAdvancedSchema
    ? (JSON.parse(value.jsonSchemaText) as Record<string, unknown>)
    : paramRowsToSchema(value.params);
  return {
    description: value.description,
    kind: value.kind,
    jsonSchema,
    implementationBinding: buildImplementationBinding(value.kind, value, passthroughBinding),
    paramBindings: buildToolParamBindings(
      value.paramBindings,
      value.useAdvancedSchema ? schemaToParamRows(jsonSchema) : value.params
    ),
    triggerGuidance: value.triggerGuidance.trim() === '' ? null : value.triggerGuidance
  };
}

// ---- implementationBinding <-> form values --------------------------------

/** Reads a tool's `implementationBinding` into the HTTP-kind form fields, tolerating a missing/malformed binding (e.g. a freshly kind-switched tool, or one saved before this UI existed). */
export function readHttpBinding(binding: Record<string, unknown> | undefined) {
  const b = (binding ?? {}) as Partial<HttpImplementationBinding>;
  const headers = b.headers && typeof b.headers === 'object' ? b.headers : {};
  const bodyType = b.bodyType ?? 'JSON';
  const isFormBody = bodyType === 'FORM_URLENCODED' && b.body && typeof b.body === 'object';
  return {
    httpMethod: (b.method ?? 'GET') as ToolFormValues['httpMethod'],
    httpUrl: typeof b.url === 'string' ? b.url : '',
    httpHeaders: Object.entries(headers).map(([key, value]) => ({ key, value: String(value) })),
    httpBodyType: bodyType,
    httpBodyContentType: typeof b.bodyContentType === 'string' ? b.bodyContentType : '',
    httpBody: typeof b.body === 'string' ? b.body : '',
    httpFormBody: isFormBody
      ? Object.entries(b.body as Record<string, string>).map(([key, value]) => ({
          key,
          value: String(value)
        }))
      : [],
    httpResponseMapping: Array.isArray(b.responseMapping)
      ? b.responseMapping.map((m) => ({
          responsePath: m.responsePath ?? '',
          stateKey: m.stateKey ?? '',
          fallback: fallbackToInputText(m.fallback)
        }))
      : []
  };
}

/** Inverse of the response-mapping row's `fallback` text field — unlike a declared parameter's
 * fallback (`coerceFallbackInput`), a response value's real type isn't known ahead of time (it's
 * whatever the called endpoint happens to return), so this coerces toward a JSON-ish guess
 * (true/false/null/number) and otherwise keeps it as a plain string, rather than coercing toward
 * one specific declared type. */
export function coerceResponseMappingFallback(raw: string): unknown {
  if (raw === '') return undefined;
  if (raw === 'true') return true;
  if (raw === 'false') return false;
  if (raw === 'null') return null;
  if (raw.trim() !== '' && !Number.isNaN(Number(raw))) return Number(raw);
  return raw;
}

export function readJavascriptBinding(binding: Record<string, unknown> | undefined) {
  const b = (binding ?? {}) as Partial<JavascriptImplementationBinding>;
  return { jsCode: typeof b.code === 'string' ? b.code : '' };
}

export function buildImplementationBinding(
  kind: ToolFormValues['kind'],
  values: ToolFormValues,
  fallback: Record<string, unknown> | undefined
): Record<string, unknown> {
  if (kind === 'HTTP') {
    const headers = Object.fromEntries(
      values.httpHeaders.filter((h) => h.key.trim() !== '').map((h) => [h.key, h.value])
    );
    const binding: HttpImplementationBinding = {
      method: values.httpMethod,
      url: values.httpUrl,
      bodyType: values.httpBodyType
    };
    if (Object.keys(headers).length > 0) binding.headers = headers;
    if (values.httpBodyType === 'FORM_URLENCODED') {
      const formBody = Object.fromEntries(
        values.httpFormBody.filter((h) => h.key.trim() !== '').map((h) => [h.key, h.value])
      );
      if (Object.keys(formBody).length > 0) binding.body = formBody;
    } else if (values.httpBodyType === 'RAW') {
      if (values.httpBody.trim() !== '') binding.body = values.httpBody;
      if (values.httpBodyContentType.trim() !== '')
        binding.bodyContentType = values.httpBodyContentType;
    } else if (values.httpBodyType === 'JSON') {
      if (values.httpBody.trim() !== '') binding.body = values.httpBody;
    }
    // NONE: no body/bodyContentType at all.
    const responseMapping: ToolResponseMapping[] = values.httpResponseMapping
      .filter((m) => m.responsePath.trim() !== '' && m.stateKey.trim() !== '')
      .map((m) => {
        const mapping: ToolResponseMapping = { responsePath: m.responsePath, stateKey: m.stateKey };
        const fallback = coerceResponseMappingFallback(m.fallback);
        if (fallback !== undefined) mapping.fallback = fallback;
        return mapping;
      });
    if (responseMapping.length > 0) binding.responseMapping = responseMapping;
    return binding as unknown as Record<string, unknown>;
  }
  if (kind === 'JAVASCRIPT') {
    const binding: JavascriptImplementationBinding = { code: values.jsCode };
    return binding as unknown as Record<string, unknown>;
  }
  // No dedicated UI for MCP_SERVER/JAVA_BEAN/LANGCHAIN4J_BUILTIN yet — pass whatever was loaded
  // straight through rather than silently dropping it.
  return fallback ?? {};
}

// ---- jsonSchema <-> structured Params builder -----------------------------

/** Best-effort JSON Schema -> structured param rows, used both to seed the builder from a loaded tool and to re-derive it after the user hand-edits the raw JSON Schema in advanced mode. */
export function schemaToParamRows(schema: Record<string, unknown> | null): ToolParamRow[] {
  if (!schema) return [];
  const properties =
    schema.properties && typeof schema.properties === 'object'
      ? (schema.properties as Record<string, Record<string, unknown>>)
      : {};
  const required = Array.isArray(schema.required) ? (schema.required as string[]) : [];
  return Object.entries(properties).map(([name, prop]) => {
    const rawType = typeof prop?.type === 'string' ? prop.type : 'string';
    const type: ParamType = (PARAM_TYPES as readonly string[]).includes(rawType)
      ? (rawType as ParamType)
      : rawType === 'integer'
        ? 'number'
        : 'string';
    return {
      name,
      type,
      description: typeof prop?.description === 'string' ? prop.description : '',
      required: required.includes(name)
    };
  });
}

/** Structured param rows -> a plain JSON Schema object — the inverse of `schemaToParamRows`, and what actually gets sent to the backend as `jsonSchema` (unless `useAdvancedSchema` is on). Rows with a blank name are skipped (not yet a real parameter). */
export function paramRowsToSchema(rows: ToolParamRow[]): Record<string, unknown> {
  const properties: Record<string, unknown> = {};
  const required: string[] = [];
  for (const row of rows) {
    const name = row.name.trim();
    if (!name) continue;
    properties[name] = row.description.trim()
      ? { type: row.type, description: row.description }
      : { type: row.type };
    if (row.required) required.push(name);
  }
  return required.length > 0
    ? { type: 'object', properties, required }
    : { type: 'object', properties };
}

// ---- ToolParamBinding <-> form values --------------------------------------

export function fallbackToInputText(fallback: unknown): string {
  if (fallback === undefined || fallback === null) return '';
  return typeof fallback === 'string' ? fallback : JSON.stringify(fallback);
}

export function coerceFallbackInput(raw: string, type: ParamType): unknown {
  if (raw === '') return undefined;
  if (type === 'number') {
    const n = Number(raw);
    return Number.isNaN(n) ? raw : n;
  }
  if (type === 'boolean') {
    if (raw === 'true') return true;
    if (raw === 'false') return false;
  }
  return raw;
}

export function paramBindingsToFormValues(
  bindings: Record<string, ToolParamBinding> | null | undefined
): Record<string, ToolParamBindingFormValue> {
  const out: Record<string, ToolParamBindingFormValue> = {};
  if (!bindings) return out;
  for (const [name, binding] of Object.entries(bindings)) {
    if (!binding || binding.source === 'AGENT') continue;
    out[name] = {
      source: binding.source,
      stateKey: binding.stateKey ?? '',
      fallback: fallbackToInputText(binding.fallback),
      varKey: binding.varKey ?? '',
      systemKey: binding.key ?? ''
    };
  }
  return out;
}

/** Only named, non-`AGENT` rows produce a wire entry — a missing entry means `AGENT` by convention (see `Tool.paramBindings`'s doc comment in `types/platform.ts`). */
export function buildToolParamBindings(
  paramBindingsForm: Record<string, ToolParamBindingFormValue>,
  params: ToolParamRow[]
): Record<string, ToolParamBinding> | undefined {
  const result: Record<string, ToolParamBinding> = {};
  for (const row of params) {
    const name = row.name.trim();
    if (!name) continue;
    const form = paramBindingsForm[name];
    if (!form || form.source === 'AGENT') continue;
    if (form.source === 'STATE') {
      if (!form.stateKey.trim()) continue;
      const binding: ToolParamBinding = { source: 'STATE', stateKey: form.stateKey };
      const fallback = coerceFallbackInput(form.fallback, row.type);
      if (fallback !== undefined) binding.fallback = fallback;
      result[name] = binding;
    } else if (form.source === 'SYSTEM') {
      if (!form.systemKey.trim()) continue;
      const binding: ToolParamBinding = { source: 'SYSTEM', key: form.systemKey };
      const fallback = coerceFallbackInput(form.fallback, row.type);
      if (fallback !== undefined) binding.fallback = fallback;
      result[name] = binding;
    } else {
      if (!form.varKey.trim()) continue;
      result[name] = { source: form.source, varKey: form.varKey };
    }
  }
  return Object.keys(result).length > 0 ? result : undefined;
}

/** Best-effort top-level `properties` names from the JSON Schema textarea, for the variable helper's `input.<name>` suggestions. */
export function readSchemaPropertyNames(jsonSchemaText: string): string[] {
  try {
    const parsed = JSON.parse(jsonSchemaText) as { properties?: Record<string, unknown> };
    return parsed.properties && typeof parsed.properties === 'object'
      ? Object.keys(parsed.properties)
      : [];
  } catch {
    return [];
  }
}

/** `JSON.parse` for a live-typed advanced-mode textarea that may transiently be invalid mid-edit — falls back to `{}` rather than throwing on every keystroke. */
export function safeJson(text: string): string {
  try {
    JSON.parse(text);
    return text;
  } catch {
    return '{}';
  }
}

/** The URL's query string as `[key, value]` pairs (shown read-only under the Request tab's "Query"). */
export function parseQueryPairs(httpUrl: string): (readonly [string, string])[] {
  const queryString = httpUrl.includes('?') ? httpUrl.slice(httpUrl.indexOf('?') + 1) : '';
  return queryString
    .split('&')
    .filter(Boolean)
    .map((pair) => {
      const eq = pair.indexOf('=');
      return eq === -1 ? ([pair, ''] as const) : ([pair.slice(0, eq), pair.slice(eq + 1)] as const);
    });
}

/** The ISO timestamp the Runs tab's history starts from, for a 24h / 7d window (relative to now). */
export function runsWindowSince(window: RunsWindow): string {
  return new Date(Date.now() - (window === '24h' ? 24 : 24 * 7) * 3600_000).toISOString();
}

/** Which editor sections differ between the live form values and the loaded snapshot. */
export function changedSectionsOf(
  values: ToolFormValues,
  snapshot: ToolFormValues
): (keyof typeof SECTION_FIELDS)[] {
  return (Object.keys(SECTION_FIELDS) as (keyof typeof SECTION_FIELDS)[]).filter((section) =>
    SECTION_FIELDS[section].some(
      (key) => JSON.stringify(values[key]) !== JSON.stringify(snapshot[key])
    )
  );
}
