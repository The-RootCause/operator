'use client';

import { SectionCard } from '@/components/platform/ds';
import type { VariableSuggestion } from '@/components/forms/fields/variable-autocomplete/variable-autocomplete';
import { VariableReferenceHelper } from '../variable-reference-helper';
import { VariableAutocompleteTextareaField } from './lazy-fields';
import type { ToolEditorForm } from './use-tool-editor-form';

/** Request tab for a JAVASCRIPT tool: the sandboxed code editor. */
export function JavascriptCodeCard({
  form,
  envId,
  inputNames,
  variableSuggestions
}: {
  form: ToolEditorForm;
  envId: string;
  inputNames: string[];
  variableSuggestions: VariableSuggestion[];
}) {
  return (
    <SectionCard
      title='Code'
      description="Runs sandboxed. The last expression's value is the tool's result."
      action={<VariableReferenceHelper envId={envId} inputNames={inputNames} variant='link' />}
      flush
    >
      <div className='px-2 py-2'>
        <form.Field
          name='jsCode'
          children={(field) => (
            <VariableAutocompleteTextareaField
              field={field}
              rows={18}
              language='javascript'
              borderless
              placeholder={
                "// the last expression's value is the tool's result (no top-level \"return\" — that's\n// only valid inside a function main(input, state, vars) { ... }); console.log/warn/error\n// are captured in the Run panel\ninput.x + (state.counter ?? 0);"
              }
              suggestions={variableSuggestions}
            />
          )}
        />
      </div>
    </SectionCard>
  );
}
