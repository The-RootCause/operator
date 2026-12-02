/** The minimal slice of a TanStack Form field API these components need — matches the `field` render-prop TanStack Form hands to both `form.Field` and `form.AppField` children. Also satisfied by a plain hand-built object (see `subagent-detail-view.tsx`'s `ConditionsEditor`), for consumers driven by local `useState` rather than a TanStack Form field. */
export interface FormFieldLike {
  name: string;
  state: {
    value: string;
    meta: { isTouched: boolean; errors: Array<{ message?: string } | undefined> };
  };
  handleChange: (value: string) => void;
  handleBlur: () => void;
}

/** A CodeMirror 6 language id this module knows how to load — pass to `language` on `VariableAutocompleteTextareaField`/`CodeMirrorField`. Omit for plain prose (agent instructions/subagent conditions use no language, or `'markdown'` for lightly-structured prose). */
export type EditorLanguage = 'javascript' | 'json' | 'markdown' | 'xml';
