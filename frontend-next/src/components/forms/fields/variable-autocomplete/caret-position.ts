/**
 * Computes the on-screen (viewport) pixel position of a caret index inside a plain `<input>` or
 * `<textarea>` — used to anchor the `{{`-autocomplete popup right at the caret instead of the
 * field's top-left corner (see `variable-autocomplete-fields.tsx`'s `SuggestionDropdown`).
 *
 * Standard "mirror div" technique (no library — `@lobehub/ui`/`@base-ui/react` don't ship one for
 * plain textareas, only for their own rich-text `EditorSlashMenu`, see that component's header
 * comment in `variable-autocomplete-fields.tsx`): an off-screen div is given the same box-sizing/
 * padding/border/font metrics as the real field (via `getComputedStyle`), filled with the text up
 * to the caret, and a marker `<span>` is appended right after that text. The marker's position
 * *within the mirror* — measured as an offset from the mirror's own box, which shares the same
 * border+padding as the real field — is then added onto the real field's own `getBoundingClientRect()`
 * to get the caret's true viewport position. This only needs to be "close enough" to anchor a popup
 * (not pixel-perfect text layout), so wrapping/scrolling edge cases beyond the common single-/few-line
 * case aren't specially handled.
 */

export interface ClientRectLike {
  x: number;
  y: number;
  top: number;
  left: number;
  right: number;
  bottom: number;
  width: number;
  height: number;
}

/** Properties that affect text layout/metrics — copied from the real field onto the mirror so its measured text wraps/sizes identically. Kebab-case for `CSSStyleDeclaration.getPropertyValue`/`setProperty`, sidestepping TS's lack of a string-indexable `CSSStyleDeclaration`. */
const MIRROR_PROPERTIES = [
  'box-sizing',
  'width',
  'overflow-x',
  'overflow-y',
  'border-top-width',
  'border-right-width',
  'border-bottom-width',
  'border-left-width',
  'border-style',
  'padding-top',
  'padding-right',
  'padding-bottom',
  'padding-left',
  'font-style',
  'font-variant',
  'font-weight',
  'font-stretch',
  'font-size',
  'font-family',
  'line-height',
  'text-align',
  'text-transform',
  'text-indent',
  'letter-spacing',
  'word-spacing',
  'tab-size'
];

let sharedMirror: HTMLDivElement | null = null;

function getMirror(): HTMLDivElement {
  if (sharedMirror && document.body.contains(sharedMirror)) return sharedMirror;
  const div = document.createElement('div');
  div.style.position = 'absolute';
  div.style.visibility = 'hidden';
  div.style.top = '0';
  div.style.left = '-9999px';
  div.style.pointerEvents = 'none';
  document.body.appendChild(div);
  sharedMirror = div;
  return div;
}

/** Best-effort caret rect in viewport coordinates (matches `Element.getBoundingClientRect()`), or `null` if the element isn't actually laid out yet (e.g. `display:none`). */
export function getCaretClientRect(el: HTMLInputElement | HTMLTextAreaElement, index: number): ClientRectLike | null {
  const fieldRect = el.getBoundingClientRect();
  if (fieldRect.width === 0 && fieldRect.height === 0) return null;

  const isInput = el.tagName === 'INPUT';
  const computed = window.getComputedStyle(el);
  const mirror = getMirror();

  mirror.innerHTML = '';
  mirror.style.whiteSpace = isInput ? 'pre' : 'pre-wrap';
  mirror.style.wordWrap = isInput ? 'normal' : 'break-word';
  mirror.style.width = isInput ? 'auto' : `${el.clientWidth}px`;
  for (const prop of MIRROR_PROPERTIES) {
    mirror.style.setProperty(prop, computed.getPropertyValue(prop));
  }

  const value = el.value;
  const clampedIndex = Math.max(0, Math.min(index, value.length));
  mirror.append(document.createTextNode(value.slice(0, clampedIndex)));
  const marker = document.createElement('span');
  // A zero-width text node collapses to nothing for `getBoundingClientRect()` purposes in some
  // browsers — a single space keeps the marker span measurable even at the very start/end of the
  // value.
  marker.textContent = '​';
  mirror.append(marker);
  mirror.append(document.createTextNode(value.slice(clampedIndex)));

  const mirrorRect = mirror.getBoundingClientRect();
  const markerRect = marker.getBoundingClientRect();

  const scrollTop = el.scrollTop;
  const scrollLeft = el.scrollLeft;
  const lineHeight = parseFloat(computed.getPropertyValue('line-height')) || markerRect.height || 16;

  const top = fieldRect.top + (markerRect.top - mirrorRect.top) - scrollTop;
  const left = fieldRect.left + (markerRect.left - mirrorRect.left) - scrollLeft;

  return {
    x: left,
    y: top,
    top,
    left,
    right: left,
    bottom: top + lineHeight,
    width: 0,
    height: lineHeight
  };
}
