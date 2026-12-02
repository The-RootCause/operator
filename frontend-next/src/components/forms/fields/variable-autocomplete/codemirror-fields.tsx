'use client';

import { Field, FieldDescription, FieldError, FieldLabel } from '@/components/ui/field';
import { cn } from '@/lib/utils';
import { autocompletion, closeBrackets } from '@codemirror/autocomplete';
import { javascript } from '@codemirror/lang-javascript';
import { json } from '@codemirror/lang-json';
import { markdown } from '@codemirror/lang-markdown';
import { xml } from '@codemirror/lang-xml';
import type { Extension } from '@codemirror/state';
import { EditorView } from '@codemirror/view';
import dynamic from 'next/dynamic';
import * as React from 'react';
import { createVariableCompletionSource } from './codemirror-completion';
import {
  appEditorBorderTheme,
  appEditorThemeExtensions,
  lineNumberExtensions,
  variableChipExtensions
} from './codemirror-theme';
import { FieldHelpIcon } from './field-help-icon';
import type { EditorLanguage, FormFieldLike } from './field-types';
import type { VariableSuggestion } from './variable-autocomplete';

/**
 * `@uiw/react-codemirror` (and CodeMirror 6 itself) needs a real DOM/`document` to construct its
 * `EditorView` — it isn't SSR-safe. Importing it directly in a page that's server-rendered (every
 * page here is, even for a `'use client'` leaf like this one — Next.js still renders client
 * components on the server for the initial HTML) throws `RangeError: Maximum call stack size
 * exceeded` deep inside CodeMirror's view/measurement code during that server pass — reproduced
 * live via Playwright against the real dev stack: intermittently a full `500` on first load,
 * intermittently a caught-and-recovered `Uncaught Error: Switched to client rendering because the
 * server rendering errored` (Next/React 19's per-boundary SSR-error recovery, which happened to
 * paper over it on some routes but not others). `next/dynamic` with `ssr: false` is the standard
 * fix — it skips the server-render pass entirely for this component and only ever constructs the
 * real editor client-side, after mount. The multi-line fields below wrap it in a container that
 * reserves the field's `minHeight` itself (independent of whether CodeMirror has mounted yet), so
 * there's no layout shift during the brief client-only mount window.
 */
const CodeMirror = dynamic(() => import('@uiw/react-codemirror'), { ssr: false });

const LANGUAGE_EXTENSIONS: Record<EditorLanguage, () => Extension> = {
  javascript: () => javascript(),
  json: () => json(),
  markdown: () => markdown(),
  xml: () => xml()
};

function resolveLanguageExtension(language?: EditorLanguage): Extension[] {
  if (!language) return [];
  return [LANGUAGE_EXTENSIONS[language]()];
}

/** basicSetup config shared by both CodeMirror hosts below — no line-number/fold-gutter/active-line chrome (these are form-field-sized editors, not a full-page code editor), and `autocompletion: false` since a real language-aware/variable-aware `autocompletion()` extension is always supplied explicitly instead (with an actual `CompletionSource`, vs. basicSetup's default which has none). `closeBrackets` stays on (the default) — that's the real bracket auto-closing this whole pass exists to adopt. */
const BASIC_SETUP = {
  lineNumbers: false,
  foldGutter: false,
  highlightActiveLine: false,
  highlightActiveLineGutter: false,
  autocompletion: false
} as const;

/**
 * Multi-line labeled field — used for the HTTP body, the JS code editor, agent instructions, and
 * subagent entry/exit conditions. Always a real CodeMirror 6 instance now (never a plain
 * `<textarea>`) — even fields with no `language` (prose: instructions/conditions) still get real
 * bracket auto-closing and the `{{`-completion tooltip, which a plain `<textarea>` can't provide
 * natively. Pass `language` to additionally get real syntax highlighting for that language.
 */
export function VariableAutocompleteTextareaField({
  field,
  label,
  required,
  description,
  helpTooltip,
  placeholder,
  rows,
  className,
  suggestions,
  language,
  borderless = false,
  lineNumbers = false
}: {
  field: FormFieldLike;
  /** Omit (or pass `''`) to render no label at all — e.g. when a section header already labels the field. */
  label?: string;
  required?: boolean;
  description?: string;
  /** One-line syntax help shown via a small "(i)" icon next to the label instead of a `description` paragraph. */
  helpTooltip?: string;
  placeholder?: string;
  rows?: number;
  className?: string;
  suggestions: VariableSuggestion[];
  /** A CodeMirror language id — when set, adds real syntax highlighting for that language. Omit for plain prose (still gets bracket auto-close + `{{`-completion). */
  language?: EditorLanguage;
  /** `true` for a caller whose field already sits inside a bordered container (e.g. the tool editor's HTTP body card) — omits the editor's own border/focus-ring so it doesn't double up. */
  borderless?: boolean;
  /** The agent instructions editor: line-number gutter + 1.75 line height. */
  lineNumbers?: boolean;
}) {
  const isInvalid = field.state.meta.isTouched && field.state.meta.errors.length > 0;

  // The completion source reads suggestions from this ref (not a closed-over prop value) so the
  // `extensions` array below only needs to change when `language`/`borderless` change, not on every
  // render where `suggestions` is a fresh array (e.g. while environment/state variables are still
  // loading) — avoids CodeMirror reconfiguring the whole editor state just because the *set* of
  // available variables changed.
  const suggestionsRef = React.useRef(suggestions);
  suggestionsRef.current = suggestions;

  const extensions = React.useMemo(() => {
    const source = createVariableCompletionSource(() => suggestionsRef.current);
    return [
      ...resolveLanguageExtension(language),
      EditorView.lineWrapping,
      closeBrackets(),
      autocompletion({
        override: [source],
        activateOnTyping: true,
        icons: false,
        closeOnBlur: true
      }),
      ...appEditorThemeExtensions,
      ...variableChipExtensions,
      ...(lineNumbers ? lineNumberExtensions : []),
      ...(borderless ? [] : [appEditorBorderTheme])
    ];
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [language, borderless, lineNumbers]);

  const minHeight = `${(rows ?? 8) * 20 + 16}px`;

  return (
    <Field data-invalid={isInvalid}>
      {label && (
        <FieldLabel htmlFor={field.name} className='flex items-center gap-1.5'>
          {label}
          {required && ' *'}
          {helpTooltip && <FieldHelpIcon tooltip={helpTooltip} />}
        </FieldLabel>
      )}
      {/* `minHeight` reserved here too (not just on `CodeMirror` itself) so there's no layout
          shift during the brief client-only window before the dynamically-imported editor mounts
          — see the `CodeMirror = dynamic(...)` comment above for why it's dynamic at all. */}
      <div style={{ minHeight }}>
        <CodeMirror
          id={field.name}
          value={field.state.value}
          placeholder={placeholder}
          onChange={(value) => field.handleChange(value)}
          onBlur={field.handleBlur}
          theme='none'
          basicSetup={BASIC_SETUP}
          extensions={extensions}
          minHeight={minHeight}
          className={cn('overflow-hidden text-sm', className)}
          aria-invalid={isInvalid}
          aria-describedby={isInvalid ? `${field.name}-error` : undefined}
        />
      </div>
      {description && <FieldDescription>{description}</FieldDescription>}
      {isInvalid && <FieldError id={`${field.name}-error`} errors={field.state.meta.errors} />}
    </Field>
  );
}

/**
 * Plain CodeMirror field — same editor host/theme/bracket-closing as
 * `VariableAutocompleteTextareaField` above but with no `{{`-completion source, for fields that
 * want real syntax highlighting without variable suggestions (the tool editor's advanced raw
 * JSON-Schema field — a schema literal has no `{{...}}` references to complete). Takes a bare
 * `value`/`onChange`/`onBlur` triple instead of a `FormFieldLike` since it isn't wrapped in a
 * labeled `Field` — callers that need a label/description wrap this themselves.
 */
export function CodeMirrorField({
  value,
  onChange,
  onBlur,
  language,
  rows,
  className,
  borderless = false
}: {
  value: string;
  onChange: (value: string) => void;
  onBlur?: () => void;
  language?: EditorLanguage;
  rows?: number;
  className?: string;
  borderless?: boolean;
}) {
  const extensions = React.useMemo(
    () => [
      ...resolveLanguageExtension(language),
      EditorView.lineWrapping,
      closeBrackets(),
      ...appEditorThemeExtensions,
      ...(borderless ? [] : [appEditorBorderTheme])
    ],
    [language, borderless]
  );

  const minHeight = `${(rows ?? 8) * 20 + 16}px`;

  return (
    <div style={{ minHeight }}>
      <CodeMirror
        value={value}
        onChange={onChange}
        onBlur={onBlur}
        theme='none'
        basicSetup={BASIC_SETUP}
        extensions={extensions}
        minHeight={minHeight}
        className={cn('overflow-hidden text-sm', className)}
      />
    </div>
  );
}
