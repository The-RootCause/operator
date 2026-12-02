// FunctionDefinition (wire / function.yaml) <-> form model, plus the deterministic hash.
import type {
  FunctionDefinition,
  FunctionParamSpec,
  FunctionParamType,
  FunctionStep,
  FunctionStepType,
  FunctionTrigger
} from '@/types/platform';
import { PARAM_TYPES, STEP_TYPES } from './constants';
import { emptyStep, uid, type FunctionForm, type StepForm } from './form';
import { jsonFieldToText, mapToRows, num, parseJsonText, rowsToMap, str } from './internal';
import { coerceParamDefault, textToValue, valueToText } from './values';

// ---- Definition -> form ----

const KNOWN_STEP_KEYS: Record<FunctionStepType, string[]> = {
  llm: ['modelConfig', 'system', 'prompt', 'temperature', 'maxTokens', 'output', 'next'],
  if: ['when', 'then', 'else'],
  switch: ['cases', 'default'],
  transform: ['expression', 'next'],
  set_state: ['values', 'next'],
  call_tool: ['tool', 'args', 'next'],
  webhook: ['url', 'method', 'headers', 'body', 'next'],
  end: ['output']
};

export function stepToForm(step: FunctionStep): StepForm {
  const type = (STEP_TYPES.includes(step.type) ? step.type : 'transform') as FunctionStepType;
  const base = emptyStep(type, str(step.id));
  const known = new Set(['id', 'type', ...KNOWN_STEP_KEYS[type]]);
  const extra: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(step)) if (!known.has(k)) extra[k] = v;
  // Keep an unknown step type visible instead of silently rewriting it.
  if (type !== step.type) extra.type = step.type;

  const s: StepForm = { ...base, extra, next: str(step.next) };
  switch (type) {
    case 'llm': {
      const output = step.output as { schema?: unknown; retries?: unknown } | undefined;
      s.modelConfig = str(step.modelConfig);
      s.system = str(step.system);
      s.prompt = str(step.prompt);
      s.temperature = num(step.temperature);
      s.maxTokens = num(step.maxTokens);
      s.structured = !!output?.schema;
      if (output?.schema) s.schemaText = JSON.stringify(output.schema, null, 2);
      s.retries = num(output?.retries);
      break;
    }
    case 'if':
      s.when = str(step.when);
      s.thenTarget = str(step['then']);
      s.elseTarget = str(step['else']);
      break;
    case 'switch':
      s.cases = Array.isArray(step.cases)
        ? (step.cases as { when?: unknown; next?: unknown }[]).map((c) => ({
            uid: uid('c'),
            when: str(c?.when),
            next: str(c?.next)
          }))
        : [];
      s.default = str(step.default);
      break;
    case 'transform':
      s.expression = str(step.expression);
      break;
    case 'set_state':
      s.values = mapToRows(step.values);
      break;
    case 'call_tool':
      s.tool = str(step.tool);
      s.args = mapToRows(step.args);
      break;
    case 'webhook':
      s.url = str(step.url);
      s.method = str(step.method) || 'POST';
      s.headers = mapToRows(step.headers);
      s.bodyText = jsonFieldToText(step.body);
      break;
    case 'end':
      s.outputText = jsonFieldToText(step.output);
      break;
  }
  return s;
}

export function definitionToForm(def: FunctionDefinition): FunctionForm {
  const known = new Set([
    'slug',
    'name',
    'description',
    'params',
    'triggers',
    'startStepId',
    'steps'
  ]);
  const extra: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(def ?? {})) if (!known.has(k)) extra[k] = v;
  return {
    slug: str(def?.slug),
    name: str(def?.name),
    description: str(def?.description),
    params: Object.entries(def?.params ?? {}).map(([name, p]) => ({
      uid: uid('p'),
      name,
      type: (PARAM_TYPES.includes(p?.type) ? p.type : 'string') as FunctionParamType,
      required: !!p?.required,
      defaultText: p?.default === undefined ? '' : valueToText(p.default),
      description: str(p?.description)
    })),
    triggers: (def?.triggers ?? []).map((t) => ({ uid: uid('t'), on: t.on, when: str(t.when) })),
    startStepId: str(def?.startStepId),
    steps: (def?.steps ?? []).map(stepToForm),
    extra
  };
}

// ---- Form -> definition ----

export function stepFromForm(s: StepForm): FunctionStep {
  const out: FunctionStep = { id: s.id.trim(), type: s.type };
  const set = (k: string, v: unknown) => {
    if (v === undefined || v === '' || v === null) return;
    out[k] = v;
  };
  switch (s.type) {
    case 'llm': {
      set('modelConfig', s.modelConfig);
      set('system', s.system);
      set('prompt', s.prompt);
      set('temperature', s.temperature);
      set('maxTokens', s.maxTokens);
      if (s.structured) {
        const parsed = parseJsonText(s.schemaText);
        // An unparseable schema is sent as its raw text so the server reports it, not silently dropped.
        const output: Record<string, unknown> = {
          schema: parsed.ok ? (parsed.value ?? {}) : s.schemaText
        };
        if (s.retries !== null) output.retries = s.retries;
        out.output = output;
      }
      set('next', s.next);
      break;
    }
    case 'if':
      set('when', s.when);
      set('then', s.thenTarget);
      set('else', s.elseTarget);
      break;
    case 'switch':
      out.cases = s.cases.map((c) => {
        const row: Record<string, unknown> = { when: c.when };
        if (c.next) row.next = c.next;
        return row;
      });
      set('default', s.default);
      break;
    case 'transform':
      set('expression', s.expression);
      set('next', s.next);
      break;
    case 'set_state':
      out.values = rowsToMap(s.values) ?? {};
      set('next', s.next);
      break;
    case 'call_tool':
      set('tool', s.tool);
      set('args', rowsToMap(s.args));
      set('next', s.next);
      break;
    case 'webhook': {
      set('url', s.url);
      if (s.method && s.method !== 'POST') out.method = s.method;
      set('headers', rowsToMap(s.headers));
      const body = parseJsonText(s.bodyText);
      set('body', body.ok ? body.value : s.bodyText);
      set('next', s.next);
      break;
    }
    case 'end': {
      const t = s.outputText.trim();
      if (t) out.output = t.startsWith('{{') ? s.outputText : textToValue(s.outputText);
      break;
    }
  }
  return { ...s.extra, ...out } as FunctionStep;
}

export function formToDefinition(form: FunctionForm): FunctionDefinition {
  const def: FunctionDefinition = { ...(form.extra as object), slug: form.slug.trim(), steps: [] };
  if (form.name.trim()) def.name = form.name.trim();
  if (form.description.trim()) def.description = form.description.trim();
  const params: Record<string, FunctionParamSpec> = {};
  for (const p of form.params) {
    if (!p.name.trim()) continue;
    const spec: FunctionParamSpec = { type: p.type };
    if (p.required) spec.required = true;
    const d = coerceParamDefault(p.type, p.defaultText);
    if (d !== undefined) spec.default = d;
    if (p.description.trim()) spec.description = p.description.trim();
    params[p.name.trim()] = spec;
  }
  if (Object.keys(params).length) def.params = params;
  if (form.triggers.length) {
    def.triggers = form.triggers.map((t) => {
      const trig: FunctionTrigger = { on: t.on };
      if (t.when.trim()) trig.when = t.when.trim();
      return trig;
    });
  }
  if (form.startStepId.trim()) def.startStepId = form.startStepId.trim();
  def.steps = form.steps.map(stepFromForm);
  return def;
}

/** Deterministic JSON (sorted keys) — the dirty check and the "this exact definition was tested" key. */
export function stableStringify(value: unknown): string {
  if (value === null || typeof value !== 'object') return JSON.stringify(value) ?? 'null';
  if (Array.isArray(value)) return `[${value.map(stableStringify).join(',')}]`;
  const entries = Object.entries(value as Record<string, unknown>)
    .filter(([, v]) => v !== undefined)
    .toSorted(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0));
  return `{${entries.map(([k, v]) => `${JSON.stringify(k)}:${stableStringify(v)}`).join(',')}}`;
}

export function definitionHash(def: FunctionDefinition): string {
  return stableStringify(def);
}
