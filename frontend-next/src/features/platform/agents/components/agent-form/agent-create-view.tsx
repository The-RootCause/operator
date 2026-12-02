'use client';

import Link from 'next/link';
import { Button, Input } from 'antd';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import { AGENT_TEMPLATES, fieldErrors } from './agent-form-constants';
import { AgentInstructionsField, AgentModelField, AgentRoutingCards } from './agent-form-fields';
import { SaveErrorNote } from './save-error-note';
import type { AgentFormController } from './use-agent-form';

/** The create-agent page: templates, one card of fields, Cancel / Create footer. */
export function AgentCreateView({ ctx }: { ctx: AgentFormController }) {
  const {
    values,
    branchName,
    isPullRequestMode,
    environment,
    defaultEnvName,
    template,
    setTemplate,
    form,
    saveError,
    base,
    isPending
  } = ctx;
  const slugPreview = values.name
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '');
  return (
    <div className='mx-auto flex w-full max-w-[760px] flex-col gap-5'>
      <div className='flex flex-col gap-2'>
        <h2 className='text-ink text-display leading-none font-semibold tracking-tight'>
          New agent
        </h2>
        <div className='text-ink-3 text-body'>
          Created on <span className='text-brand font-mono'>{branchName}</span>.{' '}
          {isPullRequestMode
            ? 'This branch is protected, so creating opens a pull request.'
            : environment?.isDefault
              ? 'This is the default branch, so the agent is live once created.'
              : defaultEnvName
                ? `${defaultEnvName.charAt(0).toUpperCase()}${defaultEnvName.slice(1)} isn't affected until you merge.`
                : "The default branch isn't affected until you merge."}
        </div>
      </div>

      <div className='grid grid-cols-1 gap-3 sm:grid-cols-3'>
        {AGENT_TEMPLATES.map((t) => (
          <button
            key={t.key}
            type='button'
            onClick={() => {
              setTemplate(t.key);
              form.setFieldValue('instructionsText', t.instructions);
            }}
            className={cn(
              'flex flex-col items-start gap-2 rounded-tile p-3.5 text-left transition-colors',
              template === t.key
                ? 'bg-primary-softer border-primary border-(length:--border-width-thick)'
                : 'bg-card border-border hover:border-border-strong border'
            )}
          >
            <span className={cn('flex', template === t.key ? 'text-primary' : 'text-ink-4')}>
              {t.icon}
            </span>
            <span className='text-ink text-body-lg font-semibold'>{t.title}</span>
            <span className='text-ink-3 text-xs'>{t.description}</span>
          </button>
        ))}
      </div>

      <form
        className='flex flex-col gap-5'
        onSubmit={(e) => {
          e.preventDefault();
          form.handleSubmit();
        }}
      >
        <div className='bg-card border-border flex flex-col gap-[18px] rounded-card border p-[22px]'>
          <div className='grid grid-cols-1 gap-4 sm:grid-cols-2'>
            <form.Field
              name='name'
              children={(field) => {
                const errors = fieldErrors(field.state.meta.errors);
                return (
                  <div className='flex flex-col gap-1.5'>
                    <label htmlFor='agent-name' className='text-ink text-body font-medium'>
                      Name
                    </label>
                    <Input
                      id='agent-name'
                      value={field.state.value}
                      onChange={(e) => field.handleChange(e.target.value)}
                      onBlur={field.handleBlur}
                      placeholder='Refund Assistant'
                      status={errors.length > 0 ? 'error' : undefined}
                      className='border-border-strong focus:border-primary h-10 rounded-input px-3 text-sm'
                    />
                    {errors.length > 0 ? (
                      errors.map((e) => (
                        <p key={e} className='text-danger-text text-xs'>
                          {e}
                        </p>
                      ))
                    ) : slugPreview ? (
                      <span className='text-ink-4 font-mono text-xs'>
                        agents/{slugPreview}/agent.yaml
                      </span>
                    ) : null}
                  </div>
                );
              }}
            />
            <div className='flex flex-col gap-1.5'>
              <span className='text-ink text-body font-medium'>Model</span>
              <AgentModelField ctx={ctx} compact={true} />
            </div>
          </div>
          <form.Field
            name='description'
            children={(field) => (
              <div className='flex flex-col gap-1.5'>
                <label htmlFor='agent-description' className='text-ink text-body font-medium'>
                  Description{' '}
                  <span className='text-ink-5 font-normal'>
                    · shown in lists, not sent to the model
                  </span>
                </label>
                <Input
                  id='agent-description'
                  value={field.state.value ?? ''}
                  onChange={(e) => field.handleChange(e.target.value)}
                  onBlur={field.handleBlur}
                  placeholder='Handles refund eligibility and starts refunds.'
                  className='border-border-strong focus:border-primary h-10 rounded-input px-3 text-sm'
                />
              </div>
            )}
          />
          <div className='flex flex-col gap-1.5'>
            <span className='text-ink text-body font-medium'>Instructions</span>
            <div className='border-border-strong bg-card min-h-[124px] overflow-hidden rounded-input border'>
              <AgentInstructionsField ctx={ctx} rows={4} />
            </div>
          </div>
        </div>

        <AgentRoutingCards ctx={ctx} />

        {saveError && <SaveErrorNote message={saveError} />}
        <div className='flex flex-wrap items-center gap-2.5'>
          <span className='text-ink-3 inline-flex flex-1 items-center gap-2 text-meta'>
            <Icons.info size={17} className='text-ink-4 shrink-0' />
            You can grant tools, knowledge and subagents once it&apos;s created.
          </span>
          <Link
            href={base}
            className='border-border-strong bg-card text-ink hover:text-ink hover:border-ink-6 inline-flex h-[38px] shrink-0 items-center rounded-button border px-3.5 text-body font-medium whitespace-nowrap transition-colors'
          >
            Cancel
          </Link>
          <Button
            type='primary'
            htmlType='submit'
            loading={isPending}
            icon={<Icons.add size={17} />}
            className='h-[38px] rounded-button px-4 text-body font-medium'
          >
            {isPullRequestMode ? 'Propose agent' : 'Create agent'}
          </Button>
        </div>
      </form>
    </div>
  );
}
