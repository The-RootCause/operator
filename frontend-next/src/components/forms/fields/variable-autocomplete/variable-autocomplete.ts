import type { EnvironmentVariable, StateVariableSummary } from '@/types/platform';
import { SYSTEM_VARIABLES } from '@/lib/system-variables';

/**
 * Pure logic behind the inline `{{`-triggered variable autocomplete used by
 * `variable-autocomplete-fields.tsx`. Kept free of JSX/React so the trigger-detection and
 * insertion math can be reasoned about (and unit-tested) independently of the DOM wiring.
 *
 * Trigger is `{{` (not a bare `{`) even though the task that requested this feature described
 * "typing `{`": real URLs and JSON request bodies use a single `{` all the time for legitimate
 * reasons (JSON object literals, URI templates), which would make a single-brace trigger fire
 * constantly and get in the way. `{{` is also what this app's own templating syntax already uses
 * (the tool editor's templating help — `{{input.x}}`/`{{state.x}}`/`{{vars.x}}`), so
 * it reads as "you're starting a reference" rather than an arbitrary new trigger character.
 *
 * v2 grammar (mirrors the backend's `VariableResolver` in `platform-langchain4j`, which is the
 * authoritative spec both sides target):
 *
 * ```
 * placeholder   := "{{" ws? path filter? ws? "}}"
 * section-open  := "{{#" ws? path ws? "}}"
 * section-inv   := "{{^" ws? path ws? "}}"
 * section-close := "{{/" ws? path ws? "}}"
 *
 * path          := namespace ("." segment)*
 * namespace     := "input" | "state" | "vars" | "system"
 * segment       := identifier "?"? index?
 * identifier    := [a-zA-Z_][a-zA-Z0-9_]*
 * index         := "[" digits "]" | "[]"
 * filter        := ws? "|" ws? "default" ws? ":" ws? literal
 * literal       := string-literal | number | "true" | "false" | "null"
 * ```
 *
 * This module only needs to know enough of that grammar to (a) decide whether the cursor is
 * currently inside an in-progress `{{...}}` reference at all, and (b) which *phase* of it — plain
 * path, a section opener/closer's path, a filter name, or a filter's literal argument — so it can
 * offer the right suggestion list. It is not a validating parser (that's the backend's
 * `VariableResolver.validate`, out of scope here) — malformed input just fails to match a trigger
 * and the dropdown stays closed, same fail-open spirit as render-time.
 */

export interface VariableSuggestion {
  /** Stable React key + what gets substring-matched against the typed query. */
  key: string;
  /** Displayed in the dropdown, e.g. `vars.SUPPORT_EMAIL`. */
  label: string;
  /** Small secondary line under the label, e.g. for the non-enumerable `state.*` hint entry. */
  hint?: string;
  /**
   * `vars` is split into `vars-global`/`vars-secret` (rather than one `vars` group with an
   * `isSecret` flag) so `SuggestionDropdown` can render them as two visually distinct groups
   * without needing to know `EnvironmentVariable`'s shape — they're still the same `vars.*`
   * namespace at resolution time (`VariableResolver` doesn't care), this split is purely a
   * suggestion-list-presentation concern, same semantic split the tool param-binding Source
   * picker already uses ("Global"/"Secret").
   */
  group: 'input' | 'vars-global' | 'vars-secret' | 'state' | 'system' | 'filter';
  /** Full text to splice in — see `applyVariableSuggestion`'s `trigger.start` doc for exactly what range this replaces (varies by phase). */
  insertText: string;
  /** Characters back from the end of `insertText` to land the cursor (default 0 = at the very end). */
  cursorOffsetFromEnd?: number;
  /**
   * True for the section-form ("as table") suggestion offered alongside an ARRAY/OBJECT-typed
   * declared state variable's plain scalar suggestion — see `buildVariableSuggestions`. Shown only
   * in `section-path` phase (i.e. right after `{{#`/`{{^`/`{{/`); the plain scalar suggestion for
   * the same key stays visible in ordinary `path` phase instead.
   */
  isSectionForm?: boolean;
}

/**
 * A JavaScript tool can still write any key at runtime via `state.set`, whether or not it's
 * declared in `state_variable_declarations` (see `@/features/platform/state-variables` — the
 * declarative registry added alongside this suggestion source) — so alongside the real declared
 * keys below, keep one static hint entry that inserts `{{state.}}` with the cursor parked right
 * before the closing `}}`, for a key that hasn't been declared yet.
 */
const STATE_HINT_SUGGESTION: VariableSuggestion = {
  key: 'state.<key>',
  label: 'state.<key>',
  hint: 'not declared above — type your own key',
  group: 'state',
  insertText: '{{state.}}',
  cursorOffsetFromEnd: 2
};

/**
 * Hardcoded, not schema-derived — the backend only exposes this one specific `input` value at one
 * specific call site: a subagent edge's `exitCondition`, folded into `DelegatingSubagentTool`'s
 * task text, where the parent's already-parsed `task` argument is the one legitimate `input.*`
 * value available (see the plan's "Closing the three 'never templated' gaps", point 3). Exported
 * so `subagent-detail-view.tsx`'s `ConditionsEditor` can append it only to the exit-condition
 * field's suggestion list, not the entry-condition one.
 */
export const INPUT_TASK_SUGGESTION: VariableSuggestion = {
  key: 'input.task',
  label: 'input.task',
  hint: "this call's delegation task text",
  group: 'input',
  insertText: '{{input.task}}'
};

/**
 * The read-only `system.*` namespace (`@/lib/system-variables`): computed by the platform per
 * message / tool call / function run, never stored — always offered, no environment data needed.
 */
export const SYSTEM_SUGGESTIONS: VariableSuggestion[] = SYSTEM_VARIABLES.map((v) => ({
  key: `system.${v.name}`,
  label: `system.${v.name}`,
  hint: v.description,
  group: 'system',
  insertText: `{{system.${v.name}}}`
}));

const ARRAY_OR_OBJECT_TYPES = new Set(['ARRAY', 'OBJECT']);

export function buildVariableSuggestions(
  inputNames: string[],
  variables: EnvironmentVariable[] | undefined,
  stateVariables?: StateVariableSummary[]
): VariableSuggestion[] {
  const inputSuggestions: VariableSuggestion[] = inputNames.map((name) => ({
    key: `input.${name}`,
    label: `input.${name}`,
    group: 'input',
    insertText: `{{input.${name}}}`
  }));
  const varSuggestions: VariableSuggestion[] = (variables ?? []).map((v) => ({
    key: `vars.${v.key}`,
    label: `vars.${v.key}`,
    group: v.isSecret ? 'vars-secret' : 'vars-global',
    insertText: `{{vars.${v.key}}}`
  }));
  // Real declared `state.*` keys — sourced from `state_variable_declarations` via
  // `GET /api/v1/environments/{envId}/state-variables` (see `state-variables/api/service.ts`).
  // Undeclared keys are still valid at runtime (a JS tool can `state.set` anything), hence
  // `STATE_HINT_SUGGESTION` staying appended after these rather than replacing it.
  //
  // Each ARRAY/OBJECT-typed key gets a *second* suggestion alongside its plain scalar one — a
  // section-form snippet for iterating/projecting it as a table (real Mustache section semantics,
  // see the grammar doc above). Both stay in the same flat list; `suggestionsForPhase` is what
  // actually splits them apart by phase (plain scalar in `path` phase, section-form in
  // `section-path` phase) so this function itself doesn't need to know about phases at all.
  const stateSuggestions: VariableSuggestion[] = [];
  for (const v of stateVariables ?? []) {
    stateSuggestions.push({
      key: `state.${v.key}`,
      label: `state.${v.key}`,
      hint: v.description ?? undefined,
      group: 'state',
      insertText: `{{state.${v.key}}}`
    });
    if (ARRAY_OR_OBJECT_TYPES.has(v.type)) {
      stateSuggestions.push({
        key: `state.${v.key}.section`,
        label: `state.${v.key} (as table)`,
        hint: v.description ?? undefined,
        group: 'state',
        insertText: `{{#state.${v.key}}}\n  {{.}}\n{{/state.${v.key}}}`,
        isSectionForm: true
      });
    }
  }
  return [...inputSuggestions, ...varSuggestions, ...stateSuggestions, STATE_HINT_SUGGESTION, ...SYSTEM_SUGGESTIONS];
}

/** v1 ships exactly one filter name — offered whenever the cursor is in `filter-name` phase (right after a bare `|`). Inserts `default:`, landing the cursor right after the colon so the next keystroke (or another autocomplete invocation) continues straight into `filter-arg` phase. */
const FILTER_NAME_SUGGESTIONS: VariableSuggestion[] = [
  {
    key: 'filter.default',
    label: 'default',
    hint: 'fallback value when missing/null',
    group: 'filter',
    insertText: 'default:'
  }
];

/** Offered in `filter-arg` phase (right after `default:`) — inserts an empty string-literal placeholder with the cursor parked between the quotes, ready to type the fallback text/number/bool/null. */
const FILTER_ARG_SUGGESTIONS: VariableSuggestion[] = [
  {
    key: 'filter.arg.placeholder',
    label: '"…"',
    hint: 'fallback literal — string, number, true/false, or null',
    group: 'filter',
    insertText: '""',
    cursorOffsetFromEnd: 1
  }
];

/** Picks which suggestion list applies for a given trigger phase — the one place that knows how `isSectionForm` and the phase-specific static filter suggestions relate. */
export function suggestionsForPhase(suggestions: VariableSuggestion[], phase: TriggerPhase): VariableSuggestion[] {
  switch (phase) {
    case 'path':
      return suggestions.filter((s) => !s.isSectionForm);
    case 'section-path':
      return suggestions.filter((s) => s.isSectionForm);
    case 'filter-name':
      return FILTER_NAME_SUGGESTIONS;
    case 'filter-arg':
      return FILTER_ARG_SUGGESTIONS;
  }
}

/** Case-insensitive substring match on the label — e.g. `va` matches `vars.*` and any `input.*` name containing "va". */
export function filterVariableSuggestions(suggestions: VariableSuggestion[], query: string): VariableSuggestion[] {
  if (query === '') return suggestions;
  const q = query.toLowerCase();
  return suggestions.filter((s) => s.label.toLowerCase().includes(q));
}

/**
 * Which part of the `{{...}}` grammar the cursor is currently inside:
 * - `path` — a plain placeholder's dotted path (`{{state.boo`).
 * - `section-path` — a section opener/closer's path, right after `{{#`/`{{^`/`{{/`.
 * - `filter-name` — right after a bare `|` (`{{state.x | de`).
 * - `filter-arg` — right after `default:` (`{{state.x | default:"fal`).
 */
export type TriggerPhase = 'path' | 'section-path' | 'filter-name' | 'filter-arg';

export interface ActiveTrigger {
  /**
   * Absolute index in the field value from which a picked suggestion's `insertText` replaces
   * through the cursor. For `path`/`section-path` this is the trigger's own opening `{{` (so a
   * pick reconstructs the *whole* placeholder/section, including any `#`/`^`/`/` sigil already
   * typed) — matches every existing suggestion's `insertText` being a full `{{...}}`. For
   * `filter-name`/`filter-arg` it's the start of that phase's own local text (right after `|` or
   * `default:`), so a pick only replaces the filter name or literal, not the whole template —
   * those suggestions don't know the path that precedes them.
   */
  start: number;
  /** Text typed since the trigger (or since the current phase began) — used to filter the list. */
  query: string;
  phase: TriggerPhase;
}

const TRIGGER = '{{';

/** Scans forward from `from` skipping whitespace; returns the index of `expected` if it's the next non-whitespace character, else `null`. Bounded lookahead (not backtracking) — same category of one-character peek the grammar already uses for `?.`. */
function skipWhitespaceIfFollowedBy(text: string, from: number, expected: string): number | null {
  let i = from;
  while (i < text.length && /\s/.test(text[i])) i++;
  return i < text.length && text[i] === expected ? i : null;
}

/**
 * Finds an in-progress, unterminated `{{...` reference ending exactly at the cursor, or null if
 * none is active. Single linear scan, no backtracking (bounded lookaheads only — matching a `[...]`
 * index's closing bracket, or whitespace-before-a-known-delimiter — same spirit as a hand-rolled
 * lexer, not a re-parse-under-multiple-hypotheses backtracker).
 */
export function findActiveTrigger(value: string, cursorPos: number): ActiveTrigger | null {
  const upToCursor = value.slice(0, cursorPos);
  const triggerStart = upToCursor.lastIndexOf(TRIGGER);
  if (triggerStart === -1) return null;

  let phase: TriggerPhase = 'path';
  let cursor = triggerStart + TRIGGER.length;
  let localStart = triggerStart;
  let query = '';
  let quoteChar: '"' | "'" | null = null;

  const sigil = upToCursor[cursor];
  if (sigil === '#' || sigil === '^' || sigil === '/') {
    phase = 'section-path';
    cursor += 1;
  }

  while (cursor < upToCursor.length) {
    const ch = upToCursor[cursor];

    // Inside an open string literal (filter-arg only): whitespace/braces are just string content —
    // this is the one real new statefulness the v2 grammar needs, replacing today's blanket
    // `/[\s{}]/` bail-out with a phase-conditional one. Only the matching quote (or a backslash
    // escape) ends it.
    if (phase === 'filter-arg' && quoteChar) {
      if (ch === '\\' && cursor + 1 < upToCursor.length) {
        query += ch + upToCursor[cursor + 1];
        cursor += 2;
        continue;
      }
      query += ch;
      cursor += 1;
      if (ch === quoteChar) quoteChar = null;
      continue;
    }

    // A closing `}}` (or a stray `{`) already typed means the last `{{` before the cursor is a
    // finished reference, not one still being typed.
    if (ch === '{' || ch === '}') return null;

    if (phase === 'path' || phase === 'section-path') {
      if (ch === '?' && upToCursor[cursor + 1] === '.') {
        // `?.` no-op safe-navigation marker — silently absorbed (matches the resolver's no-op),
        // not part of the query.
        cursor += 1;
        continue;
      }
      if (ch === '[') {
        const closeIdx = upToCursor.indexOf(']', cursor);
        if (closeIdx === -1) return null; // mid-typing an index, e.g. `[0` — no defined completion, bail like whitespace
        const inside = upToCursor.slice(cursor + 1, closeIdx);
        if (inside !== '' && !/^\d+$/.test(inside)) return null; // malformed index
        // A completed index (digits, or bare `[]`) — legal, but "no completion point after it":
        // just fold it into the query text (which won't match any suggestion label containing
        // brackets) rather than trying to offer anything further for it.
        query += upToCursor.slice(cursor, closeIdx + 1);
        cursor = closeIdx + 1;
        continue;
      }
      if (ch === '|') {
        phase = 'filter-name';
        cursor += 1;
        localStart = cursor;
        query = '';
        continue;
      }
      if (/\s/.test(ch)) {
        if (query === '') {
          // Leading `ws?` right after `{{`/`{{#`/`{{^`/`{{/`, before the path itself starts —
          // always fine per the grammar, no lookahead needed.
          cursor += 1;
          continue;
        }
        // Trailing whitespace after a path already typed — only legitimate if it's leading into
        // `| default:...`, e.g. `{{state.x | default:...}}`.
        const next = skipWhitespaceIfFollowedBy(upToCursor, cursor, '|');
        if (next === null) return null;
        cursor = next;
        continue;
      }
      query += ch;
      cursor += 1;
      continue;
    }

    if (phase === 'filter-name') {
      if (ch === ':') {
        phase = 'filter-arg';
        cursor += 1;
        localStart = cursor;
        query = '';
        continue;
      }
      if (/\s/.test(ch)) {
        if (query === '') {
          // Leading `ws?` right after `|`, before the filter name itself starts — always fine.
          cursor += 1;
          continue;
        }
        // Trailing whitespace after the name already typed — only legitimate leading into `:`,
        // e.g. `{{state.x | default :...}}`.
        const next = skipWhitespaceIfFollowedBy(upToCursor, cursor, ':');
        if (next === null) return null;
        cursor = next;
        continue;
      }
      query += ch;
      cursor += 1;
      continue;
    }

    // phase === 'filter-arg', not currently inside a quote.
    if (ch === '"' || ch === "'") {
      quoteChar = ch;
      query += ch;
      cursor += 1;
      continue;
    }
    if (/\s/.test(ch)) {
      // Leading/trailing whitespace around a bare (unquoted) literal — `ws? literal` — is always
      // harmless here, no lookahead needed.
      cursor += 1;
      continue;
    }
    query += ch;
    cursor += 1;
  }

  return { start: localStart, query, phase };
}

/** Splices `suggestion.insertText` in place of the active trigger + typed query, returning the new field value and where to put the cursor. */
export function applyVariableSuggestion(
  value: string,
  trigger: ActiveTrigger,
  cursorPos: number,
  suggestion: VariableSuggestion
): { value: string; cursorPos: number } {
  const before = value.slice(0, trigger.start);
  const after = value.slice(cursorPos);
  const nextValue = before + suggestion.insertText + after;
  const nextCursor = before.length + suggestion.insertText.length - (suggestion.cursorOffsetFromEnd ?? 0);
  return { value: nextValue, cursorPos: nextCursor };
}
