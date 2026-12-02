import type { Completion, CompletionContext, CompletionResult, CompletionSection } from '@codemirror/autocomplete';
import { filterVariableSuggestions, findActiveTrigger, suggestionsForPhase, type VariableSuggestion } from './variable-autocomplete';

/**
 * CodeMirror `CompletionSource` built directly on top of `variable-autocomplete.ts`'s pure
 * trigger-detection/suggestion-building logic — this module is the *only* new code needed to wire
 * that logic into CodeMirror 6's `autocompletion()` extension. Everything CodeMirror needs beyond
 * this (rendering the tooltip, positioning it at the caret, keyboard nav, filtering-as-you-type) is
 * its own built-in behavior; this file only needs to (a) detect an active `{{...` trigger at the
 * current cursor position using `findActiveTrigger`, and (b) turn the resulting `VariableSuggestion`
 * list into CodeMirror `Completion` objects.
 *
 * `getSuggestions` is a thunk (not a plain array) so callers can pass `() => suggestionsRef.current`
 * — the completion source itself is handed to `autocompletion({override: [...]})` once, inside a
 * `useMemo`/module-level extension array that CodeMirror doesn't need to reconfigure just because
 * the *set* of available variables changed (e.g. environment variables finished loading after the
 * editor already mounted); only the ref needs updating, not the extension.
 */
export function createVariableCompletionSource(getSuggestions: () => VariableSuggestion[]) {
  return function variableCompletionSource(context: CompletionContext): CompletionResult | null {
    const text = context.state.doc.toString();
    const trigger = findActiveTrigger(text, context.pos);
    if (!trigger) return null;

    const phaseSuggestions = suggestionsForPhase(getSuggestions(), trigger.phase);
    const filtered = filterVariableSuggestions(phaseSuggestions, trigger.query);

    return {
      from: trigger.start,
      to: context.pos,
      // We've already done the matching/filtering above (same substring logic the old hand-rolled
      // dropdown used) — `filter: false` tells CodeMirror to render exactly this list, in this
      // order, instead of re-scoring it against the `from`..`to` text with its own fuzzy matcher
      // (which would behave oddly against e.g. a `filter-arg` phase's quoted-string query).
      filter: false,
      options: filtered.map(toCompletionOption)
    };
  };
}

/** One shared `CompletionSection` object per `VariableSuggestion['group']`, matching the old `SuggestionDropdown`'s `SUGGESTION_GROUPS` headings/order — `rank` controls display order (CodeMirror otherwise sorts sections alphabetically by name). */
const GROUP_SECTIONS: Record<VariableSuggestion['group'], CompletionSection> = {
  input: { name: 'input.* — this call’s own values', rank: 0 },
  'vars-global': { name: 'vars.* — environment variables', rank: 1 },
  'vars-secret': { name: 'vars.* — secret environment variables', rank: 2 },
  state: { name: 'state.* — conversation-scoped', rank: 3 },
  system: { name: 'system.* — read-only, computed per message', rank: 4 },
  filter: { name: 'Fallback filter', rank: 5 }
};

function toCompletionOption(suggestion: VariableSuggestion): Completion {
  return {
    label: suggestion.label,
    detail: suggestion.hint,
    section: GROUP_SECTIONS[suggestion.group],
    boost: suggestion.isSectionForm ? 1 : 0,
    apply(view, _completion, from, to) {
      // `closeBrackets()` (`@codemirror/autocomplete`) already auto-inserted a closing `}}` pair
      // when the user typed the trigger's own opening `{{` (nesting: the first `{` auto-closes to
      // `{|}`, the second `{` typed immediately before that auto-closed `}` nests to `{{|}}`, per
      // ordinary bracket-pairing behavior) — that auto-closed `}}` is still sitting right after the
      // cursor, untouched, since the user has only been typing plain path/query characters since
      // (which don't "type through" a bracket the way typing a literal `}` would). A `path`/
      // `section-path` suggestion's own `insertText` *also* supplies a full closing `{{...}}` (or
      // `{{#...}}...{{/...}}`), so inserting it verbatim on top of that untouched auto-closed pair
      // would double the closing braces (`{{state.x}}` + leftover `}}` = `{{state.x}}}}`). Detect
      // that exact situation — this suggestion's own text ends in `}}` (`filter-name`/`filter-arg`
      // suggestions never do, so they're naturally unaffected) and the document still has an
      // untouched `}}` immediately after the completion range — and extend the replaced range to
      // swallow it, rather than reproducing the old hand-rolled system's approach of never having a
      // separate auto-close layer to begin with.
      let replaceTo = to;
      if (suggestion.insertText.endsWith('}}') && view.state.doc.sliceString(to, to + 2) === '}}') {
        replaceTo = to + 2;
      }
      // Same cursor-placement math as `applyVariableSuggestion` (`variable-autocomplete.ts`) — land
      // the cursor `cursorOffsetFromEnd` characters back from the end of the inserted text — just
      // expressed as a single targeted CodeMirror change instead of a full-document string splice,
      // since that's the natural unit of edit for a CodeMirror transaction.
      const cursorOffset = suggestion.cursorOffsetFromEnd ?? 0;
      const anchor = from + suggestion.insertText.length - cursorOffset;
      view.dispatch({
        changes: { from, to: replaceTo, insert: suggestion.insertText },
        selection: { anchor },
        userEvent: 'input.complete'
      });
    }
  };
}
