'use client';

/** Basics card: name (auto-slugs on create), slug, description, start step, file path. */
import { Input, Select } from 'antd';
import { Icons } from '@/components/icons';
import { Mono } from '@/components/platform/ds';
import { PanelCard } from '@/features/platform/agents/components/list-primitives';
import type { FunctionDto } from '@/types/platform';
import type { FunctionForm } from '../../lib/definition';
import { Field } from '../step-fields';
import { slugify, type FormPatch } from './shared';

export function BasicsSection({
  form,
  fn,
  isCreate,
  slugTouched,
  onSlugTouched,
  stepIds,
  issues,
  patch
}: {
  form: FunctionForm;
  fn: FunctionDto | undefined;
  isCreate: boolean;
  slugTouched: boolean;
  onSlugTouched: () => void;
  stepIds: string[];
  issues: Record<string, string[]>;
  patch: FormPatch;
}) {
  return (
    <PanelCard title='Basics' bodyClassName='grid grid-cols-1 gap-4 sm:grid-cols-2'>
      <Field label='Name' error={issues.name}>
        <Input
          value={form.name}
          onChange={(e) => {
            const name = e.target.value;
            patch(isCreate && !slugTouched ? { name, slug: slugify(name) } : { name });
          }}
          placeholder='Classify outcome'
        />
      </Field>
      <Field
        label='Slug'
        required
        hint={
          isCreate
            ? 'Lowercase, digits and dashes. Not editable later.'
            : 'Fixed — it names the file in git.'
        }
        error={issues.slug}
      >
        <Input
          value={form.slug}
          disabled={!isCreate}
          onChange={(e) => {
            onSlugTouched();
            patch({ slug: e.target.value });
          }}
          placeholder='classify-outcome'
          status={issues.slug ? 'error' : undefined}
          className='font-mono text-xs'
        />
      </Field>
      <Field label='Description' className='sm:col-span-2' error={issues.description}>
        <Input.TextArea
          value={form.description}
          onChange={(e) => patch({ description: e.target.value })}
          autoSize={{ minRows: 2, maxRows: 6 }}
          placeholder='Tags every finished transcript as resolved or not.'
        />
      </Field>
      <Field label='Start step' hint='Defaults to the first step.' error={issues.startStepId}>
        <Select
          value={form.startStepId || undefined}
          onChange={(v) => patch({ startStepId: v ?? '' })}
          allowClear
          placeholder={stepIds[0] ? `First step (${stepIds[0]})` : 'First step'}
          options={stepIds.map((id) => ({
            value: id,
            label: <span className='font-mono'>{id}</span>
          }))}
          status={issues.startStepId ? 'error' : undefined}
        />
      </Field>
      {fn?.filePath && (
        <div className='text-ink-4 flex items-center gap-2 self-end pb-1.5 text-meta'>
          <Icons.page size={14} className='shrink-0' />
          <Mono className='text-ink-3 truncate'>{fn.filePath}</Mono>
        </div>
      )}
    </PanelCard>
  );
}
