import * as React from 'react';
import { getCaretClientRect, type ClientRectLike } from './caret-position';
import {
  applyVariableSuggestion,
  filterVariableSuggestions,
  findActiveTrigger,
  suggestionsForPhase,
  type ActiveTrigger,
  type VariableSuggestion
} from './variable-autocomplete';

interface AutocompleteState {
  open: boolean;
  trigger: ActiveTrigger | null;
  activeIndex: number;
  /** Viewport rect of the caret at the moment `trigger` was computed — anchors `SuggestionDropdown` right at the typing position instead of the field's corner. `null` when it couldn't be measured (falls back to corner anchoring). */
  caretRect: ClientRectLike | null;
}

const CLOSED_STATE: AutocompleteState = {
  open: false,
  trigger: null,
  activeIndex: 0,
  caretRect: null
};

/**
 * A pending caret/selection restore for the layout effect below to apply once the DOM has
 * committed a programmatic value change (`field.handleChange` triggering a re-render). Only
 * relevant to the single-line hosts below (`VariableAutocompleteTextField`/
 * `VariableAutocompleteInlineInput`) now — the multi-line CodeMirror fields manage their own
 * cursor/selection natively via `Completion.apply`, no `selectionStart`/`setSelectionRange` needed.
 */
interface PendingCursor {
  start: number;
  end: number;
  resync: boolean;
}

/** Word characters — typing `{` right before one of these skips auto-close (just inserts a bare `{`) so e.g. typing `{` in the middle of an existing word/identifier doesn't shove a stray `}` in after it. Anything else (whitespace, punctuation, another bracket, or end-of-field) is a safe boundary to auto-close against. Only still needed for the single-line `<input>` hosts below — the multi-line CodeMirror fields get real bracket auto-closing from `closeBrackets()` (`@codemirror/autocomplete`) instead of this hand-rolled version. */
const WORD_CHAR = /\w/;

/** Shared trigger-detection/keyboard-nav/insertion/brace-auto-close behavior for the plain single-line `<input>` hosts — parameterized only by the suggestion list, the actual DOM element is supplied by each caller via `elementRef`. */
export function useVariableAutocomplete(
  suggestions: VariableSuggestion[],
  elementRef: React.RefObject<HTMLInputElement | null>
) {
  const [state, setState] = React.useState<AutocompleteState>(CLOSED_STATE);
  const suppressNextSyncRef = React.useRef(false);
  const pendingCursorRef = React.useRef<PendingCursor | null>(null);

  const phaseSuggestions = state.trigger
    ? suggestionsForPhase(suggestions, state.trigger.phase)
    : [];
  const filtered = state.trigger
    ? filterVariableSuggestions(phaseSuggestions, state.trigger.query)
    : [];
  const activeIndex = filtered.length === 0 ? 0 : Math.min(state.activeIndex, filtered.length - 1);

  function syncFromElement(
    el: HTMLInputElement | { value: string; selectionStart: number | null }
  ) {
    if (suppressNextSyncRef.current) {
      suppressNextSyncRef.current = false;
      return;
    }
    const pos = el.selectionStart ?? el.value.length;
    const trigger = findActiveTrigger(el.value, pos);
    if (!trigger) {
      setState(CLOSED_STATE);
      return;
    }
    const node = elementRef.current;
    const caretRect = node ? getCaretClientRect(node, pos) : null;
    setState({ open: true, trigger, activeIndex: 0, caretRect });
  }

  // Restores the caret to the right spot after `field.handleChange` re-renders the element with
  // the newly-spliced value — must happen post-commit (layout effect), not synchronously in the
  // click handler, since the DOM's `value` hasn't updated to the new text yet at that point.
  React.useLayoutEffect(() => {
    if (pendingCursorRef.current === null) return;
    const el = elementRef.current;
    const { start, end, resync } = pendingCursorRef.current;
    pendingCursorRef.current = null;
    if (!el) return;
    el.focus();
    el.setSelectionRange(start, end);
    if (resync) syncFromElement(el);
  });

  function close() {
    setState(CLOSED_STATE);
  }

  function select(value: string, onChange: (next: string) => void, suggestion: VariableSuggestion) {
    const el = elementRef.current;
    if (!el || !state.trigger) return;
    const cursorPos = el.selectionStart ?? value.length;
    const result = applyVariableSuggestion(value, state.trigger, cursorPos, suggestion);
    suppressNextSyncRef.current = true;
    pendingCursorRef.current = { start: result.cursorPos, end: result.cursorPos, resync: false };
    onChange(result.value);
    close();
  }

  /** Commits a programmatic value+cursor change (brace auto-close/type-through/pair-delete) and asks the layout effect above to resync trigger-detection against the result once the DOM reflects it. */
  function commitEdit(
    nextValue: string,
    cursorStart: number,
    cursorEnd: number,
    onChange: (next: string) => void
  ) {
    pendingCursorRef.current = { start: cursorStart, end: cursorEnd, resync: true };
    onChange(nextValue);
  }

  /**
   * `{`/`}`/`Backspace` handling for the single-line `<input>` hosts — see `WORD_CHAR`'s doc
   * comment for why this hand-rolled version still exists here even though the multi-line
   * CodeMirror fields now use real `closeBrackets()` instead: these are plain single-line text
   * inputs (the tool URL field, header key/value cells), never CodeMirror hosts, so there's no
   * third-party editor underneath them to delegate this to.
   */
  function handleBraceKey(
    e: React.KeyboardEvent,
    value: string,
    onChange: (next: string) => void
  ): boolean {
    if (e.metaKey || e.ctrlKey || e.altKey) return false;
    const el = elementRef.current;
    if (!el) return false;
    const selStart = el.selectionStart ?? value.length;
    const selEnd = el.selectionEnd ?? selStart;

    if (e.key === '{') {
      e.preventDefault();
      if (selStart !== selEnd) {
        const before = value.slice(0, selStart);
        const selected = value.slice(selStart, selEnd);
        const after = value.slice(selEnd);
        commitEdit(`${before}{${selected}}${after}`, selStart + 1, selEnd + 1, onChange);
        return true;
      }
      const nextChar = value[selStart];
      if (nextChar !== undefined && WORD_CHAR.test(nextChar)) {
        const nextValue = value.slice(0, selStart) + '{' + value.slice(selStart);
        commitEdit(nextValue, selStart + 1, selStart + 1, onChange);
        return true;
      }
      const nextValue = value.slice(0, selStart) + '{}' + value.slice(selStart);
      commitEdit(nextValue, selStart + 1, selStart + 1, onChange);
      return true;
    }

    if (e.key === '}') {
      if (selStart === selEnd && value[selStart] === '}') {
        e.preventDefault();
        el.setSelectionRange(selStart + 1, selStart + 1);
        syncFromElement(el);
        return true;
      }
      return false;
    }

    if (e.key === 'Backspace') {
      if (
        selStart === selEnd &&
        selStart > 0 &&
        value[selStart - 1] === '{' &&
        value[selStart] === '}'
      ) {
        e.preventDefault();
        const nextValue = value.slice(0, selStart - 1) + value.slice(selStart + 1);
        commitEdit(nextValue, selStart - 1, selStart - 1, onChange);
        return true;
      }
      return false;
    }

    return false;
  }

  function handleKeyDown(
    e: React.KeyboardEvent,
    value: string,
    onChange: (next: string) => void
  ): boolean {
    if (handleBraceKey(e, value, onChange)) return true;

    if (!state.open) return false;
    // Escape closes an open-but-empty ("No matching variables") dropdown too — only Arrow/Enter
    // need at least one suggestion to act on.
    if (e.key === 'Escape') {
      e.preventDefault();
      close();
      return true;
    }
    if (filtered.length === 0) return false;
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      setState((s) => ({ ...s, activeIndex: (activeIndex + 1) % filtered.length }));
      return true;
    }
    if (e.key === 'ArrowUp') {
      e.preventDefault();
      setState((s) => ({
        ...s,
        activeIndex: (activeIndex - 1 + filtered.length) % filtered.length
      }));
      return true;
    }
    if (e.key === 'Enter') {
      e.preventDefault();
      return true; // actual insertion happens in the caller, which has `value`/`onChange` in scope
    }
    return false;
  }

  return {
    open: state.open,
    filtered,
    activeIndex,
    caretRect: state.caretRect,
    syncFromElement,
    close,
    select,
    handleKeyDown,
    setActiveIndex: (i: number) => setState((s) => ({ ...s, activeIndex: i }))
  };
}
