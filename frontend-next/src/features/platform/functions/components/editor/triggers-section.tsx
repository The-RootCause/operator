'use client';

/**
 * Triggers card: lifecycle events that run the function, each with an optional JSONata `when`
 * guard. `conversation.started` / `turn.started` run synchronously inline with the chat and get
 * their own note under the row; the others run async after the event.
 */
import { Dropdown, Input, Select } from 'antd';
import { Icons } from '@/components/icons';
import { PanelCard } from '@/features/platform/agents/components/list-primitives';
import type { FunctionTriggerType } from '@/types/platform';
import {
  SYNC_TRIGGER_NOTE,
  TRIGGER_LABEL,
  TRIGGER_TYPES,
  uid,
  type FunctionForm
} from '../../lib/definition';
import { IssueList, type FormPatch } from './shared';

export function TriggersSection({
  form,
  issues,
  patch
}: {
  form: FunctionForm;
  issues: string[];
  patch: FormPatch;
}) {
  const usedTriggers = new Set(form.triggers.map((t) => t.on));
  const allUsed = usedTriggers.size === TRIGGER_TYPES.length;
  const hasAsync = form.triggers.some((t) => !SYNC_TRIGGER_NOTE[t.on]);

  return (
    <PanelCard
      title='Triggers'
      action={
        <Dropdown
          trigger={['click']}
          disabled={allUsed}
          menu={{
            items: TRIGGER_TYPES.filter((t) => !usedTriggers.has(t)).map((t) => ({
              key: t,
              label: TRIGGER_LABEL[t]
            })),
            onClick: ({ key }) =>
              patch({
                triggers: [
                  ...form.triggers,
                  { uid: uid('t'), on: key as FunctionTriggerType, when: '' }
                ]
              })
          }}
        >
          <button
            type='button'
            disabled={allUsed}
            className='text-primary hover:text-primary-hover inline-flex items-center gap-1 font-medium disabled:opacity-50'
          >
            <Icons.add size={15} /> Add trigger
          </button>
        </Dropdown>
      }
      bodyClassName='flex flex-col gap-3'
    >
      {form.triggers.length === 0 ? (
        <span className='text-ink-4 text-meta'>
          Manual only — run it from a conversation, the API, or the test panel.
        </span>
      ) : (
        form.triggers.map((t, i) => {
          const setT = (patchT: Partial<typeof t>) =>
            patch({
              triggers: form.triggers.map((x, j) => (j === i ? { ...x, ...patchT } : x))
            });
          const note = SYNC_TRIGGER_NOTE[t.on];
          return (
            <div
              key={t.uid}
              className='border-border flex min-w-0 flex-col gap-2 rounded-input border p-2.5'
            >
              <div className='flex min-w-0 flex-wrap items-center gap-2'>
                <Select
                  value={t.on}
                  onChange={(on) => setT({ on })}
                  options={TRIGGER_TYPES.map((x) => ({
                    value: x,
                    label: TRIGGER_LABEL[x],
                    disabled: x !== t.on && usedTriggers.has(x)
                  }))}
                  className='w-48'
                  aria-label='Trigger event'
                />
                <Input
                  value={t.when}
                  onChange={(e) => setT({ when: e.target.value })}
                  placeholder='when (optional JSONata), e.g. $count(transcript.messages) > 2'
                  className='min-w-[200px] flex-1 font-mono text-xs'
                  aria-label='Trigger condition'
                />
                <button
                  type='button'
                  aria-label='Remove trigger'
                  onClick={() => patch({ triggers: form.triggers.filter((_, j) => j !== i) })}
                  className='text-ink-4 hover:text-danger-text hover:bg-hover-wash rounded-nav flex size-8 shrink-0 items-center justify-center'
                >
                  <Icons.close size={16} />
                </button>
              </div>
              {note && (
                <span className='text-ink-4 flex items-start gap-1.5 text-caption'>
                  <Icons.info size={14} className='mt-px shrink-0' />
                  <span>{note}</span>
                </span>
              )}
            </div>
          );
        })
      )}
      {hasAsync && (
        <span className='text-ink-4 text-caption'>
          Runs async after the event; a false condition records the run as Skipped.
        </span>
      )}
      <IssueList items={issues} />
    </PanelCard>
  );
}
