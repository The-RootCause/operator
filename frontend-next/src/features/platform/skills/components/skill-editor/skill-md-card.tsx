'use client';

import * as React from 'react';
import { Input, Select } from 'antd';
import { PanelCard } from '@/features/platform/agents/components/list-primitives';
import { Field } from '@/features/platform/functions/components/step-fields';
import { DESCRIPTION_MAX, frontmatterValueText, slugify } from '../../lib/skill-form';
import { ToolNameChip } from '../skills-table';
import type { SkillEditor } from './use-skill-editor';

/** SKILL.md card: name, slug, description, allowed tools, extra frontmatter (read-only). */
export function SkillMdCard({ editor }: { editor: SkillEditor }) {
  const { form, isCreate, slugTouched, setSlugTouched, issues, patch, tools } = editor;
  const toolOptions = [
    ...new Set([...(tools ?? []).map((t) => t.slug).filter(Boolean), ...form.allowedTools])
  ]
    .toSorted((a, b) => a.localeCompare(b))
    .map((slug) => ({ value: slug, label: <span className='font-mono text-xs'>{slug}</span> }));
  const knownTools = new Set((tools ?? []).map((t) => t.slug));
  const unknownTools = tools ? form.allowedTools.filter((t) => !knownTools.has(t)) : [];
  const frontmatterEntries = Object.entries(form.frontmatter);

  return (
    <PanelCard title='SKILL.md' bodyClassName='grid grid-cols-1 gap-4 sm:grid-cols-2'>
      <Field label='Name' required error={issues.fields.name}>
        <Input
          value={form.name}
          onChange={(e) => {
            const name = e.target.value;
            patch(isCreate && !slugTouched ? { name, slug: slugify(name) } : { name });
          }}
          placeholder='Refund policy'
          status={issues.fields.name ? 'error' : undefined}
        />
      </Field>
      <Field
        label='Slug'
        required
        hint={
          isCreate
            ? 'Lowercase, digits and dashes — the folder skills/<slug>/. Not editable later.'
            : 'Fixed — it names the folder in git.'
        }
        error={issues.fields.slug}
      >
        <Input
          value={form.slug}
          disabled={!isCreate}
          onChange={(e) => {
            setSlugTouched(true);
            patch({ slug: e.target.value });
          }}
          placeholder='refund-policy'
          status={issues.fields.slug ? 'error' : undefined}
          className='font-mono text-xs'
        />
      </Field>
      <Field
        label='Description'
        required
        className='sm:col-span-2'
        hint='What the skill does and when to use it — the model sees only this until it activates the skill.'
        error={issues.fields.description}
      >
        <Input.TextArea
          value={form.description}
          onChange={(e) => patch({ description: e.target.value })}
          autoSize={{ minRows: 2, maxRows: 6 }}
          maxLength={DESCRIPTION_MAX * 2}
          placeholder='Use when a customer asks for a refund or a partial refund on an order.'
          status={issues.fields.description ? 'error' : undefined}
        />
      </Field>
      <Field
        label='Allowed tools'
        className='sm:col-span-2'
        hint='Tools this skill relies on (allowed-tools). Agents using it should be granted each one.'
        error={issues.fields.allowedTools}
      >
        <Select
          mode='tags'
          value={form.allowedTools}
          onChange={(allowedTools: string[]) => patch({ allowedTools })}
          tokenSeparators={[',', ' ']}
          options={toolOptions}
          placeholder='lookup-order issue-refund'
          aria-label='Allowed tools'
          status={issues.fields.allowedTools ? 'error' : undefined}
          className='w-full'
        />
        {unknownTools.length > 0 && (
          <span className='text-warning-text flex flex-wrap items-center gap-1 text-caption'>
            Not a tool in this environment:
            {unknownTools.map((t) => (
              <ToolNameChip key={t} name={t} missing />
            ))}
          </span>
        )}
      </Field>
      {frontmatterEntries.length > 0 && (
        <Field
          label='Other frontmatter'
          className='sm:col-span-2'
          hint='Read-only here — kept as is when you save. Edit it by importing a SKILL.md.'
        >
          <dl className='bg-surface-subtle border-border grid grid-cols-[auto_minmax(0,1fr)] gap-x-3 gap-y-1 rounded-input border px-3 py-2 font-mono text-xs'>
            {frontmatterEntries.map(([key, value]) => (
              <React.Fragment key={key}>
                <dt className='text-ink-4'>{key}:</dt>
                <dd className='text-ink-2 break-words'>{frontmatterValueText(value)}</dd>
              </React.Fragment>
            ))}
          </dl>
        </Field>
      )}
    </PanelCard>
  );
}
