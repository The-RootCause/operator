'use client';

import { Icons } from '@/components/icons';
import { FieldGroup } from '@/components/ui/field';
import { Textarea } from '@/components/ui/textarea';
import { Mono, SectionCard } from '@/components/platform/ds';
import { TOOL_KIND_OPTIONS } from '../../schemas/tool';
import type { ToolEditorForm } from './use-tool-editor-form';

/** Overview tab: name (create only — it seeds the slug), description, kind, file path, trigger guidance. */
export function OverviewTab({
  form,
  isCreate,
  filePath
}: {
  form: ToolEditorForm;
  isCreate: boolean;
  filePath: string | null | undefined;
}) {
  return (
    <div className='grid max-w-[880px] grid-cols-1 gap-5'>
      <SectionCard title='Details'>
        <FieldGroup>
          {isCreate && (
            <form.AppField
              name='name'
              children={(field) => (
                <field.TextField
                  label='Name'
                  required
                  placeholder='e.g. Lookup Order'
                  description="Used to generate this tool's slug — not editable afterward."
                />
              )}
            />
          )}
          <form.AppField
            name='description'
            children={(field) => (
              <field.TextareaField
                label='Description'
                required
                rows={3}
                placeholder="What this tool does, in the model's own terms."
              />
            )}
          />
          <form.AppField
            name='kind'
            children={(field) => (
              <field.SelectField label='Kind' required options={TOOL_KIND_OPTIONS} />
            )}
          />
          {filePath && (
            <div className='text-ink-4 flex items-center gap-2 text-meta'>
              <Icons.page size={14} className='shrink-0' />
              <Mono className='text-ink-3'>{filePath}</Mono>
            </div>
          )}
        </FieldGroup>
      </SectionCard>

      <SectionCard
        title='Triggers'
        description='When the model should call this tool — folded into its function-calling description, not enforced.'
      >
        <form.Field
          name='triggerGuidance'
          children={(field) => (
            <Textarea
              rows={3}
              placeholder='e.g. "Use this when the user asks to look up an order by id."'
              value={field.state.value}
              onBlur={field.handleBlur}
              onChange={(e) => field.handleChange(e.target.value)}
            />
          )}
        />
      </SectionCard>
    </div>
  );
}
