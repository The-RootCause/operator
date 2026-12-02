'use client';

/**
 * Inline `{{`-triggered variable autocomplete for the tool editor's URL/header/body/JS-code
 * fields — see `variable-autocomplete.ts`'s header comment for why `{{` (not a bare `{`) was
 * chosen as the trigger. This sits alongside `variable-reference-helper.tsx`'s "Insert variable"
 * button/Popover (kept as-is, a click-based fallback for browsing the same list without typing)
 * rather than replacing it.
 *
 * Two different hosts now, split by whether the field is "code-shaped" or not:
 * - **Multi-line fields** (`VariableAutocompleteTextareaField`, and the completion-less
 *   `CodeMirrorField`) render real CodeMirror 6 (`@uiw/react-codemirror`) instances. CodeMirror
 *   supplies its own correctly-positioned completion tooltip and real bracket auto-closing
 *   (`closeBrackets()`) natively — see `codemirror-completion.ts` for how `findActiveTrigger`/
 *   `suggestionsForPhase`/`filterVariableSuggestions` (this module's actual suggestion logic,
 *   unchanged) get wired into CodeMirror's `CompletionSource` contract. This replaced a prior
 *   attempt at hand-rolling both bracket-closing and tooltip positioning on top of `@lobehub/ui`'s
 *   `CodeEditor` (a bare syntax-highlighting textarea wrapper with neither feature built in) — see
 *   this file's git history (`f4f55d3`) for what that looked like and why it was replaced.
 * - **Single-line fields** (`VariableAutocompleteTextField`, `VariableAutocompleteInlineInput` —
 *   the HTTP URL field and the header key/value cells) stay on plain shadcn `Input`s with the
 *   hand-rolled `SuggestionDropdown` (`suggestion-dropdown.tsx`). These were never `CodeEditor`/code-shaped fields to
 *   begin with (no bracket-pairing behavior was ever wanted in a URL or a header name), so there's
 *   nothing here CodeMirror's own autocomplete would do better — pulling in a full CodeMirror
 *   instance for a header-name cell would be a heavier host than the field warrants. The
 *   `useFloating`-based positioning this dropdown uses is still real, correct, third-party
 *   (`@floating-ui/react-dom`) cursor-anchored positioning, not a hand-rolled math port — see the
 *   `SuggestionDropdown` doc comment for why that part was kept as-is.
 */

export { CodeMirrorField, VariableAutocompleteTextareaField } from './codemirror-fields';
export type { EditorLanguage, FormFieldLike } from './field-types';
export {
  VariableAutocompleteInlineInput,
  VariableAutocompleteTextField
} from './single-line-fields';
