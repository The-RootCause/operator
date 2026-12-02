import { HighlightStyle, syntaxHighlighting } from '@codemirror/language';
import { Prec } from '@codemirror/state';
import {
  Decoration,
  type DecorationSet,
  EditorView,
  lineNumbers,
  MatchDecorator,
  ViewPlugin,
  type ViewUpdate
} from '@codemirror/view';
import { tags as t } from '@lezer/highlight';

/**
 * A CodeMirror theme built entirely out of this app's own antd design tokens (`var(--ant-color-*)`
 * — confirmed already used the same way throughout `src/features/platform/**` and confirmed live to
 * resolve correctly in dark mode, see `src/components/layout/lobe-antd-provider.tsx`'s comments)
 * instead of a packaged CodeMirror theme (e.g. `@uiw/codemirror-theme-github`). Since these are CSS
 * custom properties, not JS-computed colors, the editor's colors/syntax highlighting repaint
 * automatically whenever antd's own theme mode flips (light/dark, or any future custom palette) —
 * no `next-themes` `resolvedTheme` plumbing needed here at all, unlike `lobe-antd-provider.tsx`'s
 * `LobeThemeBridge`, which needs that because LobeHub's `ThemeProvider` takes a `themeMode` string
 * prop rather than reading CSS vars itself. `EditorView.theme` accepts arbitrary CSS values, so
 * `var(--ant-color-text)` etc. work exactly like a literal hex color here.
 *
 * Deliberately no line-number gutter / fold gutter / active-line highlight — these are small
 * form-field-sized editors (a few lines to ~16 rows), not a full-page code editor, so the extra
 * chrome a `basicSetup` default editor normally shows would look out of place next to plain antd
 * `Input`/`Textarea` fields elsewhere in the same form.
 */
export const appEditorTheme = EditorView.theme({
  '&': {
    backgroundColor: 'var(--ant-color-bg-container, transparent)',
    color: 'var(--ant-color-text, inherit)',
    fontSize: 'var(--font-size-body)'
  },
  '&.cm-focused': {
    outline: 'none'
  },
  '.cm-content': {
    caretColor: 'var(--brand)', /* orange caret */
    fontFamily: 'var(--font-family-mono)',
    padding: '8px 0'
  },
  '.cm-line': {
    padding: '0 11px'
  },
  '.cm-scroller': {
    fontFamily: 'inherit',
    lineHeight: 'var(--line-height-relaxed)'
  },
  '.cm-gutters': {
    display: 'none'
  },
  '.cm-activeLine': {
    backgroundColor: 'transparent'
  },
  '.cm-selectionBackground, &.cm-focused .cm-selectionBackground': {
    backgroundColor: 'var(--primary-soft) !important'
  },
  '.cm-placeholder': {
    color: 'var(--ink-4)'
  },

  // Autocomplete tooltip — CodeMirror positions this at the caret automatically; only its colors
  // need to match the rest of the app.
  '.cm-tooltip': {
    border: '1px solid var(--border)',
    backgroundColor: 'var(--popover)',
    borderRadius: 'var(--radius-tile)',
    boxShadow: 'var(--elevation-pop)',
    overflow: 'hidden'
  },
  '.cm-tooltip-autocomplete': {
    minWidth: '260px',
    maxWidth: '360px'
  },
  '.cm-tooltip-autocomplete > ul': {
    fontFamily: 'inherit',
    maxHeight: '280px'
  },
  '.cm-tooltip-autocomplete > ul > li': {
    display: 'flex',
    alignItems: 'baseline',
    gap: '8px',
    padding: '5px 10px'
  },
  '.cm-tooltip-autocomplete > ul > li[aria-selected], .cm-tooltip-autocomplete > ul > completion-section + li[aria-selected]':
    {
      backgroundColor: 'var(--surface-sunken) !important',
      color: 'var(--ant-color-text, inherit)'
    },
  'completion-section': {
    display: 'list-item',
    padding: '6px 10px 2px',
    fontSize: 'var(--font-size-caption)',
    fontWeight: 500,
    color: 'var(--ink-4)',
    borderTop: '1px solid var(--border)'
  },
  '.cm-completionLabel': {
    fontFamily: 'var(--font-family-mono)',
    fontSize: 'var(--font-size-xs)'
  },
  '.cm-completionDetail': {
    fontStyle: 'normal',
    fontSize: 'var(--font-size-caption)',
    color: 'var(--ink-4)',
    marginLeft: 'auto',
    paddingLeft: '8px',
    whiteSpace: 'nowrap',
    overflow: 'hidden',
    textOverflow: 'ellipsis'
  },
  '.cm-completionMatchedText': {
    color: 'var(--primary)',
    textDecoration: 'none',
    fontWeight: 600
  }
});

/**
 * Syntax-highlighting colors, also entirely `var(--ant-color-*)`-driven for the same reason as
 * `appEditorTheme` above — a small, intentionally generic tag set (not per-language tuned) since
 * this covers JS/JSON/XML/Markdown with one shared style rather than one per language.
 */
export const appHighlightStyle = HighlightStyle.define([
  { tag: t.keyword, color: 'var(--primary)' },
  { tag: [t.name, t.propertyName, t.attributeName], color: 'var(--ant-color-text, inherit)' },
  { tag: [t.function(t.variableName), t.function(t.propertyName)], color: 'var(--primary)' },
  { tag: t.definition(t.variableName), color: 'var(--ant-color-text, inherit)' },
  { tag: [t.string, t.special(t.string)], color: 'var(--success)' },
  { tag: [t.number, t.bool, t.null, t.atom], color: 'var(--warning)' },
  { tag: t.comment, color: 'var(--ink-4)', fontStyle: 'italic' },
  { tag: [t.operator, t.punctuation, t.bracket, t.separator], color: 'var(--ant-color-text-secondary, inherit)' },
  { tag: t.meta, color: 'var(--ink-4)' },
  { tag: t.invalid, color: 'var(--destructive)' },
  { tag: t.heading, color: 'var(--ant-color-text, inherit)', fontWeight: 600 },
  { tag: t.link, color: 'var(--primary)', textDecoration: 'underline' },
  { tag: t.emphasis, fontStyle: 'italic' },
  { tag: t.strong, fontWeight: 600 }
]);

/**
 * Border/focus-ring styling, split out from `appEditorTheme` so callers whose field already sits
 * inside a bordered container (e.g. the tool editor's HTTP body card — the old `CodeEditor`
 * integration's `codeEditorVariant='borderless'`) can omit it rather than double-bordering.
 * Focus ring mirrors antd `Input`'s own `:focus` treatment (border flips to the primary color plus
 * a soft outer glow), so a CodeMirror field reads as "the same kind of form control" next to plain
 * antd inputs in the same form.
 */
export const appEditorBorderTheme = EditorView.theme({
  '&': {
    border: '1px solid var(--border)',
    borderRadius: 'var(--radius-input)',
    overflow: 'hidden',
    transition: 'border-color 0.2s, box-shadow 0.2s'
  },
  '&.cm-focused': {
    borderColor: 'var(--primary)',
    boxShadow: 'var(--elevation-focus)'
  }
});

/** Full extension bundle for visual styling — pass alongside language + autocomplete extensions. */
export const appEditorThemeExtensions = [appEditorTheme, syntaxHighlighting(appHighlightStyle)];

/**
 * `{{ … }}` variable references rendered as the design's inline chip (05: brand-soft background,
 * brand text, 4px radius, 1px 4px padding). A mark decoration only — the braces stay in the text
 * (editing stays honest; they're dimmed inside the chip rather than hidden as in the mock).
 */
const variableMatcher = new MatchDecorator({
  regexp: /\{\{\s*[^{}]+?\s*\}\}/g,
  decoration: () => Decoration.mark({ class: 'cm-var-chip' })
});
const braceMatcher = new MatchDecorator({
  regexp: /\{\{|\}\}/g,
  decoration: () => Decoration.mark({ class: 'cm-var-brace' })
});

function matcherPlugin(m: MatchDecorator) {
  return ViewPlugin.fromClass(
    class {
      decorations: DecorationSet;
      constructor(view: EditorView) {
        this.decorations = m.createDeco(view);
      }
      update(u: ViewUpdate) {
        this.decorations = m.updateDeco(u, this.decorations);
      }
    },
    { decorations: (v) => v.decorations }
  );
}

export const variableChipExtensions = [
  matcherPlugin(variableMatcher),
  matcherPlugin(braceMatcher),
  EditorView.theme({
    '.cm-var-chip': {
      backgroundColor: 'var(--brand-soft)',
      color: 'var(--brand)',
      borderRadius: 'var(--radius-tag)',
      padding: '1px 4px'
    },
    '.cm-var-brace': {
      opacity: '0.55'
    }
  })
];

/**
 * The agent instructions editor: a right-aligned line-number gutter in `--ink-6`
 * (padding 14px 10px 14px 20px), 1.75 line height, text 14px top/bottom.
 */
export const lineNumberExtensions = [
  lineNumbers(),
  // Prec.high: must beat `appEditorTheme`'s `.cm-gutters { display: none }` / padding rules.
  Prec.highest(EditorView.theme({
    '.cm-gutters': {
      display: 'flex',
      backgroundColor: 'transparent',
      border: 'none',
      color: 'var(--ink-6)',
      fontFamily: 'var(--font-family-mono)'
    },
    '.cm-lineNumbers .cm-gutterElement': {
      padding: '0 10px 0 20px',
      minWidth: '0',
      textAlign: 'right',
      userSelect: 'none'
    },
    '.cm-scroller': {
      lineHeight: 'var(--line-height-editor)'
    },
    '.cm-content': {
      padding: '14px 0',
      color: 'var(--editor-foreground)'
    },
    '.cm-line': {
      padding: '0 20px 0 8px'
    }
  }))
];
