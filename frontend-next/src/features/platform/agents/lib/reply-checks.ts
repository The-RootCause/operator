// Form ⇄ `runtime.guardrails` conversion and client-side validation for the agent page's
// "Reply checks" card. Mirrors the backend's reply-guardrail options: same keys, same canonical form
// (false/empty values omitted, `reprompt` omitted when default), same limits and same error paths
// (`runtime.guardrails.forbiddenPatterns[1]`, `runtime.guardrails.ordering[0].pattern`, …), so a
// field error from the API lands on the same input as a local one. The backend is authoritative for
// regexes (Java and JS dialects differ slightly); the local check only catches the obvious mistakes.

import type {
  AgentRuntimeOptions,
  ReplyGuardrailOptions,
  ReplyOrderingRule
} from '@/types/platform';

export const GUARDRAILS_PATH = 'runtime.guardrails';
export const MAX_SENTENCES_MIN = 1;
export const MAX_SENTENCES_MAX = 50;
export const MAX_PATTERNS = 20;
export const MAX_PATTERN_LENGTH = 300;
export const MAX_INSTRUCTION_LENGTH = 2000;
export const DEFAULT_MAX_ATTEMPTS = 1;

const STATE_KEY = /^[A-Za-z0-9_.-]{1,64}$/;

export interface ReplyChecksFormState {
  /** master switch; off = no `guardrails` key at all */
  enabled: boolean;
  /** `null` = no sentence limit */
  maxSentences: number | null;
  languageMatch: boolean;
  /** optional fallback state key (`languageMatch: {stateKey}`) */
  languageStateKey: string;
  toolNarration: boolean;
  forbiddenPatterns: string[];
  requiredPatterns: string[];
  ordering: ReplyOrderingRule[];
  grounding: boolean;
  /** `''` = automatic (the project's utility model) */
  groundingModelConfigId: string;
  /** 0 = observe only, 1 (default) or 2 corrective re-prompts */
  maxAttempts: number;
  instruction: string;
}

export const EMPTY_REPLY_CHECKS_FORM: ReplyChecksFormState = {
  enabled: false,
  maxSentences: null,
  languageMatch: false,
  languageStateKey: '',
  toolNarration: false,
  forbiddenPatterns: [],
  requiredPatterns: [],
  ordering: [],
  grounding: false,
  groundingModelConfigId: '',
  maxAttempts: DEFAULT_MAX_ATTEMPTS,
  instruction: ''
};

export function guardrailsToForm(
  guardrails: ReplyGuardrailOptions | null | undefined
): ReplyChecksFormState {
  const form: ReplyChecksFormState = {
    ...EMPTY_REPLY_CHECKS_FORM,
    forbiddenPatterns: [],
    requiredPatterns: [],
    ordering: []
  };
  if (!guardrails || typeof guardrails !== 'object') return form;
  form.enabled = true;
  if (typeof guardrails.maxSentences === 'number') form.maxSentences = guardrails.maxSentences;
  const language = guardrails.languageMatch;
  if (language) {
    form.languageMatch = true;
    if (typeof language === 'object') form.languageStateKey = language.stateKey ?? '';
  }
  form.toolNarration = guardrails.toolNarration === true;
  form.forbiddenPatterns = [...(guardrails.forbiddenPatterns ?? [])];
  form.requiredPatterns = [...(guardrails.requiredPatterns ?? [])];
  form.ordering = (guardrails.ordering ?? []).map((r) => ({
    pattern: r.pattern ?? '',
    notBefore: r.notBefore ?? ''
  }));
  const grounding = guardrails.grounding;
  if (grounding) {
    form.grounding = true;
    if (typeof grounding === 'object') form.groundingModelConfigId = grounding.modelConfigId ?? '';
  }
  if (guardrails.reprompt) {
    if (typeof guardrails.reprompt.maxAttempts === 'number')
      form.maxAttempts = guardrails.reprompt.maxAttempts;
    form.instruction = guardrails.reprompt.instruction ?? '';
  }
  return form;
}

/** Whether at least one check is set (the reprompt settings alone don't count). */
export function hasAnyCheck(form: ReplyChecksFormState): boolean {
  return (
    form.maxSentences !== null ||
    form.languageMatch ||
    form.toolNarration ||
    form.forbiddenPatterns.length > 0 ||
    form.requiredPatterns.length > 0 ||
    form.ordering.length > 0 ||
    form.grounding
  );
}

/**
 * The canonical `runtime.guardrails` object, or `null` when the switch is off or no check is set.
 * Rows are sent as-is (blank ones included) so a backend error index matches the form row; the
 * client-side validation rejects blank rows before a save.
 */
export function formToGuardrails(form: ReplyChecksFormState): ReplyGuardrailOptions | null {
  if (!form.enabled || !hasAnyCheck(form)) return null;
  const out: ReplyGuardrailOptions = {};
  if (form.maxSentences !== null) out.maxSentences = form.maxSentences;
  if (form.languageMatch) {
    const stateKey = form.languageStateKey.trim();
    out.languageMatch = stateKey ? { stateKey } : true;
  }
  if (form.toolNarration) out.toolNarration = true;
  if (form.forbiddenPatterns.length > 0) out.forbiddenPatterns = [...form.forbiddenPatterns];
  if (form.requiredPatterns.length > 0) out.requiredPatterns = [...form.requiredPatterns];
  if (form.ordering.length > 0) {
    out.ordering = form.ordering.map((r) => ({ pattern: r.pattern, notBefore: r.notBefore }));
  }
  if (form.grounding) {
    out.grounding = form.groundingModelConfigId
      ? { modelConfigId: form.groundingModelConfigId }
      : true;
  }
  const instruction = form.instruction.trim() ? form.instruction : '';
  if (form.maxAttempts !== DEFAULT_MAX_ATTEMPTS || instruction) {
    out.reprompt = {};
    if (form.maxAttempts !== DEFAULT_MAX_ATTEMPTS) out.reprompt.maxAttempts = form.maxAttempts;
    if (instruction) out.reprompt.instruction = instruction;
  }
  return out;
}

/**
 * `runtime` with its `guardrails` key replaced (or removed when `guardrails` is null); every other
 * key is preserved. `null` when nothing is left (= no runtime block).
 */
export function applyGuardrails(
  runtime: AgentRuntimeOptions | null | undefined,
  guardrails: ReplyGuardrailOptions | null
): AgentRuntimeOptions | null {
  const out: AgentRuntimeOptions = {};
  for (const [key, value] of Object.entries(runtime ?? {})) {
    if (key !== 'guardrails' && value !== undefined) out[key] = value;
  }
  if (guardrails) out.guardrails = guardrails;
  return Object.keys(out).length > 0 ? out : null;
}

function regexError(pattern: string): string | null {
  if (!pattern.trim()) return 'Enter a pattern or remove this row';
  if (pattern.length > MAX_PATTERN_LENGTH) return `At most ${MAX_PATTERN_LENGTH} characters`;
  try {
    // compiled only to surface a syntax error
    void new RegExp(pattern, 'i');
    return null;
  } catch (e) {
    return `Not a valid regular expression${e instanceof Error && e.message ? ` (${e.message})` : ''}`;
  }
}

function validatePatternList(
  errors: Record<string, string>,
  key: 'forbiddenPatterns' | 'requiredPatterns',
  patterns: string[]
) {
  const path = `${GUARDRAILS_PATH}.${key}`;
  if (patterns.length > MAX_PATTERNS) errors[path] = `At most ${MAX_PATTERNS} patterns`;
  patterns.forEach((p, i) => {
    const error = regexError(p);
    if (error) errors[`${path}[${i}]`] = error;
  });
}

/**
 * Client-side checks keyed by the backend's full error path (`runtime.guardrails.…`). Empty when
 * valid (or when the switch is off: nothing is sent then).
 */
export function validateReplyChecksForm(form: ReplyChecksFormState): Record<string, string> {
  const errors: Record<string, string> = {};
  if (!form.enabled) return errors;
  const p = GUARDRAILS_PATH;
  if (form.maxSentences !== null) {
    const n = form.maxSentences;
    if (!Number.isInteger(n) || n < MAX_SENTENCES_MIN || n > MAX_SENTENCES_MAX) {
      errors[`${p}.maxSentences`] =
        `A whole number from ${MAX_SENTENCES_MIN} to ${MAX_SENTENCES_MAX}`;
    }
  }
  if (form.languageMatch) {
    const key = form.languageStateKey.trim();
    if (key && !STATE_KEY.test(key)) {
      errors[`${p}.languageMatch.stateKey`] =
        'Letters, digits, _ . or - only (at most 64 characters)';
    }
  }
  validatePatternList(errors, 'forbiddenPatterns', form.forbiddenPatterns);
  validatePatternList(errors, 'requiredPatterns', form.requiredPatterns);
  if (form.ordering.length > MAX_PATTERNS)
    errors[`${p}.ordering`] = `At most ${MAX_PATTERNS} rules`;
  form.ordering.forEach((rule, i) => {
    const pattern = regexError(rule.pattern);
    if (pattern) errors[`${p}.ordering[${i}].pattern`] = pattern;
    const notBefore = regexError(rule.notBefore);
    if (notBefore) errors[`${p}.ordering[${i}].notBefore`] = notBefore;
  });
  if (!Number.isInteger(form.maxAttempts) || form.maxAttempts < 0 || form.maxAttempts > 2) {
    errors[`${p}.reprompt.maxAttempts`] = 'Choose 0, 1 or 2';
  }
  if (form.instruction.length > MAX_INSTRUCTION_LENGTH) {
    errors[`${p}.reprompt.instruction`] = `At most ${MAX_INSTRUCTION_LENGTH} characters`;
  }
  return errors;
}
