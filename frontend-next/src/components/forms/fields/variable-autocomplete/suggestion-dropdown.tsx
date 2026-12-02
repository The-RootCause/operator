'use client';

import { cn } from '@/lib/utils';
import { autoUpdate, flip, offset, shift, useFloating } from '@floating-ui/react-dom';
import { createPortal } from 'react-dom';
import type { ClientRectLike } from './caret-position';
import type { VariableSuggestion } from './variable-autocomplete';

// Generic headings — this dropdown is shared across the single-line call sites (tool URL field,
// header key/value cells). `vars` is split into `vars-global`/`vars-secret` groups (see
// `VariableSuggestion['group']`'s doc comment) so the popup visually separates plain environment
// variables from secret-flagged ones even though both resolve through the same `vars.*` namespace.
// The multi-line CodeMirror fields group the exact same way via `codemirror-completion.ts`'s
// `GROUP_SECTIONS` — kept in sync by hand since they render through two different mechanisms
// (CodeMirror's native `section`/`CompletionSection` vs. this plain `<div>` list).
const SUGGESTION_GROUPS: Array<{ group: VariableSuggestion['group']; heading: string }> = [
  { group: 'input', heading: 'input.* — this call’s own values' },
  { group: 'vars-global', heading: 'vars.* — environment variables' },
  { group: 'vars-secret', heading: 'vars.* — secret environment variables' },
  { group: 'state', heading: 'state.* — conversation-scoped' },
  { group: 'system', heading: 'system.* — read-only, computed per message' },
  { group: 'filter', heading: 'Fallback filter' }
];

/**
 * The `{{`-autocomplete popup for the single-line hosts — floats at the caret's actual on-screen
 * position (via `anchorRect`, computed by `caret-position.ts`'s mirror-div technique) instead of
 * the field's top-left corner, using `@floating-ui/react-dom`'s `useFloating`. The multi-line
 * CodeMirror fields don't need this at all — CodeMirror's own `autocompletion()` extension renders
 * and positions its completion tooltip natively, correctly, with no extra plumbing.
 */
export function SuggestionDropdown({
  suggestions,
  activeIndex,
  anchorRect,
  onHover,
  onPick
}: {
  suggestions: VariableSuggestion[];
  activeIndex: number;
  /** Caret's viewport rect from `getCaretClientRect`, or `null` if it couldn't be measured — falls back to anchoring at the field's own top-left corner. */
  anchorRect: ClientRectLike | null;
  onHover: (index: number) => void;
  onPick: (suggestion: VariableSuggestion) => void;
}) {
  const { refs: floating, floatingStyles } = useFloating({
    open: true,
    strategy: 'fixed',
    placement: 'bottom-start',
    middleware: [offset(6), flip({ padding: 8 }), shift({ padding: 8 })],
    whileElementsMounted: autoUpdate,
    elements: { reference: anchorRect ? { getBoundingClientRect: () => anchorRect } : null }
  });

  const listContent = (
    <div
      role='listbox'
      className='bg-popover text-popover-foreground z-50 max-h-64 w-80 overflow-y-auto rounded-md border p-1 shadow-md'
    >
      {suggestions.length === 0 ? (
        <div className='text-muted-foreground px-2 py-3 text-sm'>No matching variables.</div>
      ) : (
        SUGGESTION_GROUPS.map(({ group, heading }) => {
          const items = suggestions.filter((s) => s.group === group);
          if (items.length === 0) return null;
          return (
            <div key={group}>
              <div className='text-muted-foreground px-2 pt-1.5 pb-1 text-xs font-medium'>
                {heading}
              </div>
              {items.map((s) => {
                const index = suggestions.indexOf(s);
                const active = index === activeIndex;
                return (
                  <button
                    key={s.key}
                    type='button'
                    role='option'
                    aria-selected={active}
                    className={cn(
                      'flex w-full flex-col items-start rounded-sm px-2 py-1.5 text-left text-sm',
                      active ? 'bg-muted' : 'hover:bg-muted/60'
                    )}
                    onMouseEnter={() => onHover(index)}
                    // `onMouseDown` (not `onClick`) + `preventDefault` so the field never blurs —
                    // clicking a suggestion shouldn't interrupt typing.
                    onMouseDown={(e) => {
                      e.preventDefault();
                      onPick(s);
                    }}
                  >
                    <span className='font-mono'>{s.label}</span>
                    {s.hint && <span className='text-muted-foreground text-xs'>{s.hint}</span>}
                  </button>
                );
              })}
            </div>
          );
        })
      )}
    </div>
  );

  // `anchorRect` unmeasurable (e.g. the field isn't laid out yet) — fall back to the old
  // corner-anchored inline rendering rather than a mis-positioned portal.
  if (!anchorRect) {
    return <div className='absolute top-full left-0 mt-1'>{listContent}</div>;
  }

  if (typeof document === 'undefined') return null;
  return createPortal(
    // oxlint's `react/refs` rule flags this as "accessing a ref during render" — a false positive:
    // `floating.setFloating` is `useFloating`'s callback-ref *setter* function (not a `.current`
    // read), the ordinary way floating-ui's low-level API attaches its position tracking to a DOM
    // node. Passing a callback ref as a JSX `ref` prop is exactly the sanctioned React pattern this
    // rule means to police *reads* of, not writes/setters — same shape of pre-existing false
    // positive already present elsewhere in this codebase (e.g. `components/ui/info-button.tsx`).
    // eslint-disable-next-line react/refs
    <div ref={floating.setFloating} style={floatingStyles}>
      {listContent}
    </div>,
    document.body
  );
}
