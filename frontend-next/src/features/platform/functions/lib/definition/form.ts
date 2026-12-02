// The editor's form model and its factories (empty step / form, fresh ids).
import type { FunctionParamType, FunctionStepType, FunctionTriggerType } from '@/types/platform';

export interface KvRow {
  uid: string;
  key: string;
  /** Template text; a JSON literal (`true`, `42`, `{…}`) keeps its type on the way out. */
  value: string;
}

export interface ParamRow {
  uid: string;
  name: string;
  type: FunctionParamType;
  required: boolean;
  /** Raw text; coerced by `type` on the way out (blank = no default). */
  defaultText: string;
  description: string;
}

export interface TriggerRow {
  uid: string;
  on: FunctionTriggerType;
  when: string;
}

export interface CaseRow {
  uid: string;
  when: string;
  next: string;
}

export interface StepForm {
  uid: string;
  id: string;
  type: FunctionStepType;
  next: string;
  // llm
  modelConfig: string;
  system: string;
  prompt: string;
  temperature: number | null;
  maxTokens: number | null;
  structured: boolean;
  schemaText: string;
  retries: number | null;
  // if / switch
  when: string;
  /** `if.then` on the wire (renamed: an object with a `then` key is a thenable). */
  thenTarget: string;
  /** `if.else` on the wire. */
  elseTarget: string;
  cases: CaseRow[];
  default: string;
  // transform
  expression: string;
  // set_state / call_tool
  values: KvRow[];
  tool: string;
  args: KvRow[];
  // webhook
  url: string;
  method: string;
  headers: KvRow[];
  bodyText: string;
  // end
  outputText: string;
  /** Unknown keys from the source step, written back as-is. */
  extra: Record<string, unknown>;
}

export interface FunctionForm {
  slug: string;
  name: string;
  description: string;
  params: ParamRow[];
  triggers: TriggerRow[];
  startStepId: string;
  steps: StepForm[];
  extra: Record<string, unknown>;
}

let uidCounter = 0;
export function uid(prefix = 'r'): string {
  uidCounter += 1;
  return `${prefix}${uidCounter.toString(36)}${Math.random().toString(36).slice(2, 6)}`;
}

const DEFAULT_SCHEMA = { type: 'object', required: [] as string[], properties: {} };

export function emptyStep(type: FunctionStepType, id: string): StepForm {
  return {
    uid: uid('s'),
    id,
    type,
    next: '',
    modelConfig: '',
    system: '',
    prompt: '',
    temperature: null,
    maxTokens: null,
    structured: false,
    schemaText: JSON.stringify(DEFAULT_SCHEMA, null, 2),
    retries: null,
    when: '',
    thenTarget: '',
    elseTarget: '',
    cases: type === 'switch' ? [{ uid: uid('c'), when: '', next: '' }] : [],
    default: '',
    expression: '',
    values: type === 'set_state' ? [{ uid: uid('k'), key: '', value: '' }] : [],
    tool: '',
    args: [],
    url: '',
    method: 'POST',
    headers: [],
    bodyText: '',
    outputText: '',
    extra: {}
  };
}

export function emptyForm(): FunctionForm {
  return {
    slug: '',
    name: '',
    description: '',
    params: [],
    triggers: [],
    startStepId: '',
    steps: [emptyStep('llm', 'classify'), emptyStep('end', 'done')].map((s, i) =>
      i === 0 ? { ...s, next: 'done' } : s
    ),
    extra: {}
  };
}

/** A step id not yet used: `<type>`, `<type>_2`, … */
export function nextStepId(type: FunctionStepType, steps: Pick<StepForm, 'id'>[]): string {
  const used = new Set(steps.map((s) => s.id));
  if (!used.has(type)) return type;
  for (let i = 2; ; i++) if (!used.has(`${type}_${i}`)) return `${type}_${i}`;
}
