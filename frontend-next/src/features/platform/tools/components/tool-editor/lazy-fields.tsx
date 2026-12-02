'use client';

import dynamic from 'next/dynamic';
import { Skeleton } from 'antd';

// `ssr: false` dynamic imports — see agent-form.tsx's identical comment for the full root-cause
// writeup (CodeMirror 6 isn't SSR-safe; merely importing anything from this module, even one of
// the plain-Input single-line exports below, pulls in its static `@codemirror/*` imports on the
// server too — so every export from this module needs the same treatment, not just the two that
// actually render a CodeMirror instance).
export const CodeMirrorField = dynamic(
  () =>
    import('@/components/forms/fields/variable-autocomplete/variable-autocomplete-fields').then(
      (m) => m.CodeMirrorField
    ),
  { ssr: false, loading: () => <Skeleton active paragraph={{ rows: 6 }} /> }
);
export const VariableAutocompleteInlineInput = dynamic(
  () =>
    import('@/components/forms/fields/variable-autocomplete/variable-autocomplete-fields').then(
      (m) => m.VariableAutocompleteInlineInput
    ),
  { ssr: false, loading: () => <Skeleton.Input active size='small' /> }
);
export const VariableAutocompleteTextareaField = dynamic(
  () =>
    import('@/components/forms/fields/variable-autocomplete/variable-autocomplete-fields').then(
      (m) => m.VariableAutocompleteTextareaField
    ),
  { ssr: false, loading: () => <Skeleton active paragraph={{ rows: 4 }} /> }
);
export const VariableAutocompleteTextField = dynamic(
  () =>
    import('@/components/forms/fields/variable-autocomplete/variable-autocomplete-fields').then(
      (m) => m.VariableAutocompleteTextField
    ),
  { ssr: false, loading: () => <Skeleton.Input active size='small' block /> }
);
