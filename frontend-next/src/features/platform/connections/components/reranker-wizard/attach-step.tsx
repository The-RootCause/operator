'use client';

/**
 * Step 4 — Attach. Knowledge bases as checkable rows (all checked by
 * default), in the wizards' table / card language. Saving sets each checked KB's
 * `retrieval.rerankerId` (contract §2).
 */

import { Checkbox, MonoChip, StepHeading, WizardCallout, thCls } from '@/components/platform/connection-wizard/primitives';
import { cn } from '@/lib/utils';
import type { KnowledgeBaseOption } from '../../api/service';

export function AttachStep({
  kbOptions,
  loading,
  error,
  selected,
  onChange,
  saveError
}: {
  kbOptions: KnowledgeBaseOption[];
  loading: boolean;
  error: string | null;
  selected: string[];
  onChange: (ids: string[]) => void;
  saveError: string | null;
}) {
  const allOn = kbOptions.length > 0 && kbOptions.every((k) => selected.includes(k.id));
  return (
    <>
      <StepHeading
        title='Which knowledge bases should use it?'
        description='Checked knowledge bases rerank their search results with this connection before the agent reads them.'
      />
      <div className='flex max-w-[566px] flex-col gap-4'>
        {loading ? (
          <div className='text-body text-ink-4'>Loading knowledge bases…</div>
        ) : error ? (
          <WizardCallout tone='danger'>{error}</WizardCallout>
        ) : kbOptions.length === 0 ? (
          <WizardCallout tone='neutral' title='No knowledge bases yet'>
            You can save the reranker now and attach it from a knowledge base’s retrieval settings later.
          </WizardCallout>
        ) : (
          <div className='bg-card border-border overflow-hidden rounded-card border'>
            <div className={cn(thCls, 'flex items-center gap-3 px-4')}>
              <Checkbox
                checked={allOn}
                onChange={(v) => onChange(v ? kbOptions.map((k) => k.id) : [])}
                label='Select all knowledge bases'
              />
              <span className='flex-1'>Knowledge base</span>
              <span>Documents</span>
            </div>
            {kbOptions.map((kb) => {
              const on = selected.includes(kb.id);
              return (
                <label
                  key={kb.id}
                  className={cn(
                    'border-surface-sunken flex cursor-pointer items-center gap-3 border-t px-4 py-3 transition-colors',
                    on ? 'bg-primary-softer' : 'hover:bg-hover-wash'
                  )}
                >
                  <Checkbox
                    checked={on}
                    onChange={(v) => onChange(v ? [...selected, kb.id] : selected.filter((x) => x !== kb.id))}
                    label={`Use for ${kb.name} (${kb.envName})`}
                  />
                  <span className='text-body min-w-0 flex-1 truncate font-medium'>{kb.name}</span>
                  <MonoChip>{kb.envName}</MonoChip>
                  <span className='text-ink-4 w-[72px] shrink-0 text-right font-mono text-xs'>{kb.docCount} docs</span>
                </label>
              );
            })}
          </div>
        )}
        <div className='text-ink-4 text-xs'>
          Unchecked knowledge bases keep their current reranker. You can change this later in each knowledge base’s
          retrieval settings.
        </div>
        {saveError && (
          <WizardCallout tone='danger' title='Couldn’t save the reranker'>
            {saveError}
          </WizardCallout>
        )}
      </div>
    </>
  );
}
