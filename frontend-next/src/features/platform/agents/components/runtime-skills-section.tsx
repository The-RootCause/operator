'use client';

import Link from 'next/link';
import { useQuery } from '@tanstack/react-query';
import { Button, Input, Select, Switch } from 'antd';
import { Icons } from '@/components/icons';
import { skillsQueryOptions } from '@/features/platform/skills/api/queries';
import { isSkillsUnavailableError } from '@/features/platform/skills/api/service';
import {
  librarySkillSlugs,
  skillErrors,
  withLibrarySlugs,
  type RuntimeFormState,
  type SkillItemForm
} from '../lib/runtime-options';

const { TextArea } = Input;

function Errors({ messages }: { messages?: string[] }) {
  if (!messages || messages.length === 0) return null;
  return (
    <>
      {messages.map((m) => (
        <p key={m} className='text-danger-text text-xs'>
          {m}
        </p>
      ))}
    </>
  );
}

/**
 * `runtime.skills` on the Runtime card: library skills (multi-select over `GET …/skills`), inline
 * skills (name / description / content), and the "Scope tools to skills" switch (`scopeTools`).
 * Controlled — part of the agent's runtime form, saved by the sticky Save bar. Without a skills
 * library (404) only inline skills are offered.
 */
export function RuntimeSkillsSection({
  envId,
  skillsHref,
  value,
  onChange,
  errors
}: {
  envId: string;
  /** the environment's Skills page */
  skillsHref: string;
  value: RuntimeFormState;
  onChange: (next: RuntimeFormState) => void;
  errors: Record<string, string>;
}) {
  const library = useQuery(skillsQueryOptions(envId));
  const unavailable = isSkillsUnavailableError(library.error);
  const { byItem, general } = skillErrors(errors);
  const set = (patch: Partial<RuntimeFormState>) => onChange({ ...value, ...patch });
  const setItem = (index: number, patch: Partial<Extract<SkillItemForm, { kind: 'inline' }>>) =>
    set({
      skills: value.skills.map((s, i) =>
        i === index && s.kind === 'inline' ? { ...s, ...patch } : s
      )
    });

  const selected = librarySkillSlugs(value.skills);
  const known = new Map((library.data ?? []).map((s) => [s.slug, s] as const));
  const options = [
    ...(library.data ?? []).map((s) => ({
      value: s.slug,
      label: (
        <span className='flex min-w-0 items-baseline gap-2'>
          <span className='text-ink truncate'>{s.name || s.slug}</span>
          <span className='text-ink-4 font-mono text-caption'>{s.slug}</span>
        </span>
      ),
      title: s.description
    })),
    ...selected
      .filter((slug) => !known.has(slug))
      .map((slug) => ({
        value: slug,
        label: (
          <span className='text-warning-text font-mono text-xs'>
            {slug}
            {library.isSuccess ? ' (not in the library)' : ''}
          </span>
        ),
        title: slug
      }))
  ];
  const libraryErrors = value.skills.flatMap((s, i) =>
    s.kind === 'library' ? (byItem[i] ?? []) : []
  );
  const unknownCount = value.skills.filter((s) => s.kind === 'unknown').length;
  const hasItems = value.skills.length > 0;

  return (
    <div className='border-border flex flex-col gap-3 border-t pt-4'>
      <div className='flex min-w-0 flex-col gap-0.5'>
        <span className='text-ink inline-flex items-center gap-1.5 text-body font-medium'>
          <Icons.skills size={16} className='text-ink-4' />
          Skills
        </span>
        <p className='text-ink-4 text-xs leading-normal'>
          The model sees each skill&apos;s name and description and loads its instructions only when
          it decides the skill fits.
        </p>
      </div>

      {!unavailable && (
        <div className='flex flex-col gap-1.5'>
          <span className='text-ink text-xs font-medium'>From the library</span>
          <Select
            mode='multiple'
            value={selected}
            onChange={(slugs: string[]) => set({ skills: withLibrarySlugs(value.skills, slugs) })}
            options={options}
            loading={library.isLoading}
            placeholder={
              library.isSuccess && library.data.length === 0
                ? 'No skills in this environment yet'
                : 'Choose skills'
            }
            optionFilterProp='title'
            status={libraryErrors.length > 0 ? 'error' : undefined}
            aria-label='Library skills'
            className='w-full'
          />
          <Errors messages={libraryErrors} />
          <p className='text-ink-4 text-xs leading-normal'>
            Manage the library on the{' '}
            <Link href={skillsHref} className='text-primary underline-offset-2 hover:underline'>
              Skills page
            </Link>
            .
          </p>
        </div>
      )}

      <div className='flex flex-col gap-2'>
        <span className='text-ink text-xs font-medium'>Inline skills</span>
        {value.skills.map((s, i) =>
          s.kind !== 'inline' ? null : (
            <div key={i} className='border-border flex flex-col gap-2 rounded-input border p-2.5'>
              <div className='flex items-center gap-2'>
                <Input
                  value={s.name}
                  onChange={(e) => setItem(i, { name: e.target.value })}
                  placeholder='name'
                  aria-label={`Inline skill ${i + 1} name`}
                  status={errors[`skills[${i}].name`] ? 'error' : undefined}
                  className='w-1/3 min-w-0 rounded-input font-mono text-xs'
                />
                <Input
                  value={s.description}
                  onChange={(e) => setItem(i, { description: e.target.value })}
                  placeholder='When to use it'
                  aria-label={`Inline skill ${i + 1} description`}
                  status={errors[`skills[${i}].description`] ? 'error' : undefined}
                  className='min-w-0 flex-1 rounded-input text-xs'
                />
                <Button
                  type='text'
                  size='small'
                  aria-label={`Remove inline skill ${i + 1}`}
                  icon={<Icons.close size={15} />}
                  onClick={() => set({ skills: value.skills.filter((_, j) => j !== i) })}
                />
              </div>
              <TextArea
                value={s.content}
                onChange={(e) => setItem(i, { content: e.target.value })}
                autoSize={{ minRows: 3, maxRows: 14 }}
                placeholder='Markdown instructions'
                aria-label={`Inline skill ${i + 1} instructions`}
                status={errors[`skills[${i}].content`] ? 'error' : undefined}
                className='rounded-input font-mono text-xs'
              />
              <Errors messages={byItem[i]} />
            </div>
          )
        )}
        <Button
          size='small'
          icon={<Icons.add size={15} />}
          className='w-fit'
          onClick={() =>
            set({
              skills: [...value.skills, { kind: 'inline', name: '', description: '', content: '' }]
            })
          }
        >
          Add inline skill
        </Button>
        {unavailable && (
          <p className='text-ink-4 text-xs leading-normal'>
            This server has no skills library, so only inline skills are available.
          </p>
        )}
        {unknownCount > 0 && (
          <p className='text-ink-4 text-xs leading-normal'>
            {unknownCount === 1 ? 'One more item' : `${unknownCount} more items`} in this
            agent&apos;s skills can&apos;t be shown here and {unknownCount === 1 ? 'is' : 'are'}{' '}
            kept as is.
          </p>
        )}
      </div>

      <div className='flex items-start gap-3'>
        <div className='flex min-w-0 flex-1 flex-col gap-0.5'>
          <span className='text-ink text-body font-medium'>Scope tools to skills</span>
          <p className='text-ink-4 text-xs leading-normal'>
            Tools a skill names in allowed-tools are offered to the model only after it activates
            that skill.
          </p>
        </div>
        <Switch
          checked={value.scopeTools}
          disabled={!hasItems && !value.scopeTools}
          onChange={(scopeTools) => set({ scopeTools })}
          aria-label='Scope tools to skills'
        />
      </div>
      <Errors messages={general} />
    </div>
  );
}
