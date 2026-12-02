// Form ⇄ `runtime` conversion and client-side validation for the agent page's Runtime card.
// Mirrors the backend's `AgentRuntimeOptions` / `DirectToolOptions` (platform-langchain4j
// `com.platform.langchain4j.runtime`): same keys, same rules, same error paths, so a field error
// from the API (`field: "runtime.directTool.tool"`) lands on the same input as a local one.

import type {
  AgentRetrievalOptions,
  AgentRoutingOptions,
  AgentRuntimeOptions,
  DirectToolOptions,
  InlineRuntimeSkill,
  RuntimeSkillItem
} from '@/types/platform';

export const HANDOFF_TOOL_NAME = 'request_human_handoff';

const TOOL_NAME = /^[A-Za-z0-9_-]{1,64}$/;

/** Keys this card edits; every other key of an existing runtime object is preserved on save. */
const EDITED_KEYS = ['inheritSharedInstructions', 'inheritGuardrails', 'directTool', 'skills', 'retrieval', 'routing'] as const;
/** `runtime.routing` keys this card edits. */
const EDITED_ROUTING_KEYS = ['hopCapFallbackMessage'];
/** Backend limit for `runtime.routing.hopCapFallbackMessage`. */
export const HOP_CAP_FALLBACK_MAX = 2000;
/** `runtime.retrieval` keys this card edits; other keys of an existing retrieval object are kept. */
const EDITED_RETRIEVAL_KEYS = ['queryTransform', 'minRelevance', 'weakHitThreshold', 'llmRerankModelConfigId'];
const EDITED_QUERY_TRANSFORM_KEYS = ['enabled', 'modelConfig', 'historyTurns'];

/**
 * One `runtime.skills` item: a library skill (by slug), an inline skill, or an item this editor
 * doesn't understand (kept verbatim so it round-trips).
 */
export type SkillItemForm =
  | { kind: 'library'; slug: string }
  | {
      kind: 'inline';
      name: string;
      description: string;
      content: string;
      /** Other keys of the inline object, sent back unchanged. */
      extra?: Record<string, unknown>;
    }
  | { kind: 'unknown'; value: unknown };

export interface ArgumentRow {
  name: string;
  /** a `{{...}}` template, or JSON text when `json` is set (a non-string value loaded from the agent) */
  value: string;
  json?: boolean;
}

export interface CaseRow {
  value: string;
  text: string;
}

export interface RuntimeFormState {
  inheritSharedInstructions: boolean;
  inheritGuardrails: boolean;
  directToolEnabled: boolean;
  tool: string;
  args: ArgumentRow[];
  messageMode: 'text' | 'switch';
  messageText: string;
  select: string;
  cases: CaseRow[];
  defaultText: string;
  /** `runtime.skills` items, in order. */
  skills: SkillItemForm[];
  /** `runtime.skills.scopeTools`: a skill's allowed tools are offered only once it's activated. */
  scopeTools: boolean;
  /** `retrieval.queryTransform.enabled` */
  queryTransformEnabled: boolean;
  /** `retrieval.queryTransform.modelConfig`; '' = the project's utility model */
  queryTransformModelConfig: string;
  /** `retrieval.queryTransform.historyTurns`; null = default (3) */
  queryTransformHistoryTurns: number | null;
  /** null = inherit from the knowledge base */
  minRelevance: number | null;
  weakHitThreshold: number | null;
  /** '' = the knowledge base's setting */
  llmRerankModelConfigId: string;
  /** `routing.hopCapFallbackMessage`; '' = the platform default */
  hopCapFallbackMessage: string;
}

export const EMPTY_RUNTIME_FORM: RuntimeFormState = {
  inheritSharedInstructions: true,
  inheritGuardrails: true,
  directToolEnabled: false,
  tool: '',
  args: [],
  messageMode: 'text',
  messageText: '',
  select: '',
  cases: [],
  defaultText: '',
  skills: [],
  scopeTools: false,
  queryTransformEnabled: false,
  queryTransformModelConfig: '',
  queryTransformHistoryTurns: null,
  minRelevance: null,
  weakHitThreshold: null,
  llmRerankModelConfigId: '',
  hopCapFallbackMessage: ''
};

const num = (v: unknown): number | null => (typeof v === 'number' && Number.isFinite(v) ? v : null);
const str = (v: unknown): string => (typeof v === 'string' ? v : '');

function skillItemToForm(item: unknown): SkillItemForm {
  if (typeof item === 'string') return { kind: 'library', slug: item };
  if (item && typeof item === 'object' && !Array.isArray(item)) {
    const { name, description, content, ...extra } = item as Record<string, unknown>;
    if (typeof name === 'string' || typeof content === 'string') {
      const form: SkillItemForm = {
        kind: 'inline',
        name: typeof name === 'string' ? name : '',
        description: typeof description === 'string' ? description : '',
        content: typeof content === 'string' ? content : ''
      };
      if (Object.keys(extra).length > 0) form.extra = extra;
      return form;
    }
  }
  return { kind: 'unknown', value: item };
}

function skillItemFromForm(item: SkillItemForm): RuntimeSkillItem | unknown {
  if (item.kind === 'library') return item.slug.trim();
  if (item.kind === 'unknown') return item.value;
  const inline: InlineRuntimeSkill = {
    ...item.extra,
    name: item.name.trim(),
    description: item.description.trim(),
    content: item.content
  };
  return inline;
}

/** `runtime.skills` in either accepted shape → items + scopeTools. */
export function skillsToForm(value: unknown): { skills: SkillItemForm[]; scopeTools: boolean } {
  if (Array.isArray(value)) return { skills: value.map(skillItemToForm), scopeTools: false };
  if (value && typeof value === 'object') {
    const { items, scopeTools } = value as { items?: unknown; scopeTools?: unknown };
    return {
      skills: Array.isArray(items) ? items.map(skillItemToForm) : [],
      scopeTools: scopeTools === true
    };
  }
  return { skills: [], scopeTools: false };
}

/**
 * The `runtime.skills` value to send, canonical like the backend: the plain array unless
 * `scopeTools` is on (then `{ items, scopeTools: true }`); `undefined` when there are no items.
 */
export function skillsFromForm(skills: SkillItemForm[], scopeTools: boolean): unknown {
  const items = skills
    .filter((s) => !(s.kind === 'library' && !s.slug.trim()))
    .map(skillItemFromForm);
  if (items.length === 0) return undefined;
  return scopeTools ? { items, scopeTools: true } : items;
}

/** The library slugs in the items, in order. */
export function librarySkillSlugs(skills: SkillItemForm[]): string[] {
  return skills.flatMap((s) => (s.kind === 'library' ? [s.slug] : []));
}

/**
 * Items after picking `slugs` in the library multi-select: inline/unknown items and still-picked
 * library items keep their place, newly picked slugs are appended.
 */
export function withLibrarySlugs(skills: SkillItemForm[], slugs: string[]): SkillItemForm[] {
  const picked = new Set(slugs);
  const kept = skills.filter((s) => s.kind !== 'library' || picked.has(s.slug));
  const have = new Set(librarySkillSlugs(kept));
  return [
    ...kept,
    ...slugs.filter((slug) => !have.has(slug)).map((slug) => ({ kind: 'library' as const, slug }))
  ];
}

/**
 * Error messages for one skill item (`skills[i]`, `skills[i].name`, `skills.items[i]…`, `skills.i…`)
 * and the rest of the `skills…` errors (the whole block, `scopeTools`, …).
 */
export function skillErrors(errors: Record<string, string>): {
  byItem: Record<number, string[]>;
  general: string[];
} {
  const byItem: Record<number, string[]> = {};
  const general: string[] = [];
  for (const [path, message] of Object.entries(errors)) {
    if (!/^skills(\b|$)/.test(path)) continue;
    const m = /^skills(?:\.items)?(?:\[(\d+)\]|\.(\d+))/.exec(path);
    if (m) {
      const i = Number(m[1] ?? m[2]);
      byItem[i] = [...(byItem[i] ?? []), message];
    } else {
      general.push(message);
    }
  }
  return { byItem, general };
}

export function runtimeToForm(runtime: AgentRuntimeOptions | null | undefined): RuntimeFormState {
  const form: RuntimeFormState = { ...EMPTY_RUNTIME_FORM, args: [], cases: [], skills: [] };
  if (!runtime) return form;
  const skills = skillsToForm(runtime.skills);
  form.skills = skills.skills;
  form.scopeTools = skills.scopeTools;
  form.inheritSharedInstructions = runtime.inheritSharedInstructions !== false;
  form.inheritGuardrails = runtime.inheritGuardrails !== false;
  const direct = runtime.directTool;
  if (direct) {
    form.directToolEnabled = true;
    form.tool = direct.tool ?? '';
    form.args = Object.entries(direct.arguments ?? {}).map(([name, value]) =>
      typeof value === 'string' ? { name, value } : { name, value: JSON.stringify(value), json: true }
    );
    if (typeof direct.message === 'string') {
      form.messageMode = 'text';
      form.messageText = direct.message;
    } else if (direct.message) {
      form.messageMode = 'switch';
      form.select = direct.message.select ?? '';
      form.cases = Object.entries(direct.message.cases ?? {}).map(([value, text]) => ({ value, text }));
      form.defaultText = direct.message.default ?? '';
    }
  }
  const retrieval = runtime.retrieval;
  if (retrieval && typeof retrieval === 'object') {
    const qt = retrieval.queryTransform;
    if (qt && typeof qt === 'object') {
      form.queryTransformEnabled = qt.enabled === true;
      form.queryTransformModelConfig = str(qt.modelConfig);
      form.queryTransformHistoryTurns = num(qt.historyTurns);
    }
    form.minRelevance = num(retrieval.minRelevance);
    form.weakHitThreshold = num(retrieval.weakHitThreshold);
    form.llmRerankModelConfigId = str(retrieval.llmRerankModelConfigId);
  }
  const routing = runtime.routing;
  if (routing && typeof routing === 'object') form.hopCapFallbackMessage = str(routing.hopCapFallbackMessage);
  return form;
}

function argumentValue(row: ArgumentRow): unknown {
  if (!row.json) return row.value;
  try {
    return JSON.parse(row.value);
  } catch {
    return row.value;
  }
}

/**
 * The runtime object to send: `existing` with the edited keys replaced (defaults omitted, so an agent
 * left on the defaults sends `null` = no runtime block). Unknown keys of `existing` are kept as-is.
 */
export function formToRuntime(
  form: RuntimeFormState,
  existing?: AgentRuntimeOptions | null
): AgentRuntimeOptions | null {
  const out: AgentRuntimeOptions = {};
  for (const [key, value] of Object.entries(existing ?? {})) {
    if (!(EDITED_KEYS as readonly string[]).includes(key) && value !== undefined && value !== null) {
      out[key] = value;
    }
  }
  if (!form.inheritSharedInstructions) out.inheritSharedInstructions = false;
  if (!form.inheritGuardrails) out.inheritGuardrails = false;
  if (form.directToolEnabled) {
    const args: Record<string, unknown> = {};
    for (const row of form.args) {
      if (row.name.trim()) args[row.name.trim()] = argumentValue(row);
    }
    const directTool: DirectToolOptions = {
      tool: form.tool.trim(),
      message:
        form.messageMode === 'switch'
          ? {
              select: form.select,
              cases: Object.fromEntries(
                form.cases.filter((c) => c.value.trim()).map((c) => [c.value.trim(), c.text])
              ),
              default: form.defaultText
            }
          : form.messageText
    };
    if (Object.keys(args).length > 0) directTool.arguments = args;
    out.directTool = directTool;
  }
  const skills = skillsFromForm(form.skills, form.scopeTools);
  if (skills !== undefined) out.skills = skills as AgentRuntimeOptions['skills'];
  const retrieval = formToRetrieval(form, existing?.retrieval);
  if (retrieval) out.retrieval = retrieval;
  const routing = formToRouting(form, existing?.routing);
  if (routing) out.routing = routing;
  return Object.keys(out).length > 0 ? out : null;
}

function keepUnknown(existing: unknown, edited: string[]): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  if (!existing || typeof existing !== 'object' || Array.isArray(existing)) return out;
  for (const [key, value] of Object.entries(existing as Record<string, unknown>)) {
    if (!edited.includes(key) && value !== undefined && value !== null) out[key] = value;
  }
  return out;
}

/**
 * `runtime.retrieval` from the form: empty fields omitted, `undefined` when nothing is set (the key
 * is then dropped). `queryTransform` is sent while enabled, or while a model / history depth is set.
 */
export function formToRetrieval(
  form: RuntimeFormState,
  existing?: AgentRetrievalOptions | null
): AgentRetrievalOptions | undefined {
  const out: AgentRetrievalOptions = keepUnknown(existing, EDITED_RETRIEVAL_KEYS);
  const model = form.queryTransformModelConfig.trim();
  const turns = form.queryTransformHistoryTurns;
  const qtExtra = keepUnknown(existing?.queryTransform, EDITED_QUERY_TRANSFORM_KEYS);
  if (form.queryTransformEnabled || model || turns !== null || Object.keys(qtExtra).length > 0) {
    out.queryTransform = {
      ...qtExtra,
      enabled: form.queryTransformEnabled,
      ...(model ? { modelConfig: model } : {}),
      ...(turns !== null ? { historyTurns: turns } : {})
    };
  }
  if (form.minRelevance !== null) out.minRelevance = form.minRelevance;
  if (form.weakHitThreshold !== null) out.weakHitThreshold = form.weakHitThreshold;
  if (form.llmRerankModelConfigId.trim()) out.llmRerankModelConfigId = form.llmRerankModelConfigId.trim();
  return Object.keys(out).length > 0 ? out : undefined;
}

/** `runtime.routing` from the form: a blank fallback is omitted; `undefined` when nothing is set. */
export function formToRouting(
  form: RuntimeFormState,
  existing?: AgentRoutingOptions | null
): AgentRoutingOptions | undefined {
  const out: AgentRoutingOptions = keepUnknown(existing, EDITED_ROUTING_KEYS);
  if (form.hopCapFallbackMessage.trim()) out.hopCapFallbackMessage = form.hopCapFallbackMessage;
  return Object.keys(out).length > 0 ? out : undefined;
}

/** Same ranges as the backend's retrieval options parser; keyed by path without `runtime.`. */
function validateRetrieval(form: RuntimeFormState, errors: Record<string, string>) {
  const turns = form.queryTransformHistoryTurns;
  if (turns !== null && (!Number.isInteger(turns) || turns < 1 || turns > 20))
    errors['retrieval.queryTransform.historyTurns'] = 'A whole number from 1 to 20';
  const unit = (key: 'minRelevance' | 'weakHitThreshold') => {
    const v = form[key];
    if (v !== null && (v < 0 || v > 1)) errors[`retrieval.${key}`] = 'A number from 0 to 1';
  };
  unit('minRelevance');
  unit('weakHitThreshold');
}

/**
 * Client-side checks, keyed by the backend's error path (without the `runtime.` prefix). Empty when
 * valid. Same rules as `DirectToolOptions.parse`.
 */
export function validateRuntimeForm(form: RuntimeFormState): Record<string, string> {
  const errors: Record<string, string> = validateSkillItems(form.skills);
  validateRetrieval(form, errors);
  if (form.hopCapFallbackMessage.length > HOP_CAP_FALLBACK_MAX)
    errors['routing.hopCapFallbackMessage'] = `At most ${HOP_CAP_FALLBACK_MAX} characters`;
  if (!form.directToolEnabled) return errors;
  const tool = form.tool.trim();
  if (!tool) errors['directTool.tool'] = 'Pick the tool to call';
  else if (!TOOL_NAME.test(tool))
    errors['directTool.tool'] = 'Letters, digits, _ or - only (at most 64 characters)';
  const names = new Set<string>();
  form.args.forEach((row, i) => {
    const name = row.name.trim();
    if (!name && row.value.trim()) errors[`directTool.arguments.${i}`] = 'Name this argument';
    else if (name && names.has(name)) errors[`directTool.arguments.${i}`] = `Duplicate argument '${name}'`;
    if (name) names.add(name);
  });
  if (form.messageMode === 'text') {
    if (!form.messageText.trim()) errors['directTool.message'] = 'Write the reply sent after the tool call';
    return errors;
  }
  if (!form.select.trim()) errors['directTool.message.select'] = 'Pick what selects the case, e.g. {{state.language}}';
  const filled = form.cases.filter((c) => c.value.trim());
  if (filled.length === 0) errors['directTool.message.cases'] = 'Add at least one case';
  const seen = new Set<string>();
  form.cases.forEach((c, i) => {
    const value = c.value.trim();
    if (!value && c.text.trim()) errors[`directTool.message.cases.${i}`] = 'Give this case a value';
    else if (value && !c.text.trim()) errors[`directTool.message.cases.${i}`] = 'Write the reply for this case';
    else if (value && seen.has(value)) errors[`directTool.message.cases.${i}`] = `Duplicate case '${value}'`;
    if (value) seen.add(value);
  });
  if (!form.defaultText.trim()) errors['directTool.message.default'] = 'Write the reply used when no case matches';
  return errors;
}

/** Skill-item checks, keyed `skills[i].<field>` (same rules as the backend's inline-skill parse). */
function validateSkillItems(skills: SkillItemForm[]): Record<string, string> {
  const errors: Record<string, string> = {};
  const slugs = new Set<string>();
  const names = new Set<string>();
  skills.forEach((s, i) => {
    if (s.kind === 'library') {
      const slug = s.slug.trim();
      if (slug && slugs.has(slug)) errors[`skills[${i}]`] = `'${slug}' is listed twice`;
      slugs.add(slug);
    } else if (s.kind === 'inline') {
      const name = s.name.trim();
      if (!name) errors[`skills[${i}].name`] = 'Name this skill';
      else if (names.has(name)) errors[`skills[${i}].name`] = `Duplicate skill name '${name}'`;
      if (!s.description.trim()) errors[`skills[${i}].description`] = 'Say when to use this skill';
      if (!s.content.trim()) errors[`skills[${i}].content`] = 'Write the skill instructions';
      if (name) names.add(name);
    }
  });
  return errors;
}

/** Key-order-independent JSON, for "did the runtime change" checks. */
export function stableStringify(value: unknown): string {
  if (Array.isArray(value)) return `[${value.map(stableStringify).join(',')}]`;
  if (value && typeof value === 'object') {
    return `{${Object.keys(value as Record<string, unknown>)
      .toSorted()
      .map((k) => `${JSON.stringify(k)}:${stableStringify((value as Record<string, unknown>)[k])}`)
      .join(',')}}`;
  }
  return JSON.stringify(value ?? null);
}

export function runtimeEquals(
  a: AgentRuntimeOptions | null | undefined,
  b: AgentRuntimeOptions | null | undefined
): boolean {
  const norm = (r: AgentRuntimeOptions | null | undefined) =>
    r && Object.keys(r).length > 0 ? stableStringify(r) : 'null';
  return norm(a) === norm(b);
}

/**
 * A 400 from `POST /agents` / `PUT .../changes` tied to a routing field: `{field, message}` →
 * `{target, path, message}` where `target` is `runtime` (path without `runtime.`), `sharedInstructionsText`
 * or `guardrailsText`. `null` for any other error.
 */
export function routingFieldError(
  error: unknown
): { target: 'runtime' | 'sharedInstructionsText' | 'guardrailsText'; path: string; message: string } | null {
  if (!error || typeof error !== 'object') return null;
  const { field, message } = error as { field?: unknown; message?: unknown };
  if (typeof field !== 'string') return null;
  const text = typeof message === 'string' ? message : 'Invalid value';
  if (field === 'runtime') return { target: 'runtime', path: '', message: text };
  if (field.startsWith('runtime.')) return { target: 'runtime', path: field.slice('runtime.'.length), message: stripPath(text) };
  if (field === 'sharedInstructionsText' || field === 'guardrailsText') return { target: field, path: '', message: text };
  return null;
}

/** The backend prefixes runtime messages with `runtime.<path>: `; the inline error doesn't need it. */
function stripPath(message: string): string {
  const match = /^runtime\.[^:]*: ([\s\S]*)$/.exec(message);
  return match ? match[1] : message;
}

/** Tool names a direct-tool agent can call: its granted tools' names plus the handoff built-in. */
export function directToolOptions(grantedToolSlugs: string[], current?: string): string[] {
  const names = new Set<string>(grantedToolSlugs.filter(Boolean));
  names.add(HANDOFF_TOOL_NAME);
  if (current?.trim()) names.add(current.trim());
  return [...names].toSorted((a, b) => a.localeCompare(b));
}
