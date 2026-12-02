'use client';

/** Step 4 — Use in knowledge (RadioCards like the shared dialog form's choice cards). */

import { Checkbox, RadioCard, StepHeading, WizardCallout } from '@/components/platform/connection-wizard/primitives';
import { cn } from '@/lib/utils';
import type { KnowledgeBaseOption } from '../../api/service';
import type { VectorDbPayload } from '../../types';

type Use = VectorDbPayload['useInKnowledge'];

export function KnowledgeStep({
  value,
  onChange,
  knowledgeBases,
  loading,
  connectionId,
  saveError
}: {
  value: Use;
  onChange: (v: Use) => void;
  knowledgeBases: KnowledgeBaseOption[];
  loading: boolean;
  connectionId?: string;
  saveError: string | null;
}) {
  const move = value.mode === 'MOVE';
  const toggle = (id: string, on: boolean) =>
    onChange({ ...value, knowledgeBaseIds: on ? [...value.knowledgeBaseIds, id] : value.knowledgeBaseIds.filter((x) => x !== id) });

  return (
    <div className='flex max-w-[566px] flex-col gap-5'>
      <StepHeading title='Use it in knowledge' description='Move knowledge bases onto this database now, or keep it ready for later.' />
      <div role='radiogroup' className='flex flex-col gap-3'>
        <RadioCard
          mono={false}
          checked={move}
          onSelect={() => onChange({ ...value, mode: 'MOVE' })}
          title='Move existing knowledge here'
          description='Pick the knowledge bases that should store their embeddings in this database.'
        />
        {move && (
          <div className='bg-card border-border overflow-hidden rounded-tile border'>
            {loading ? (
              <div className='text-body text-ink-4 px-4 py-3'>Loading knowledge bases…</div>
            ) : knowledgeBases.length === 0 ? (
              <div className='text-body text-ink-4 px-4 py-3'>No knowledge bases in this project yet.</div>
            ) : (
              knowledgeBases.map((kb, i) => {
                const already = !!connectionId && kb.vectorDatabaseId === connectionId;
                const on = value.knowledgeBaseIds.includes(kb.id) || already;
                return (
                  <label
                    key={kb.id}
                    className={cn('text-body flex cursor-pointer items-center gap-3 px-4 py-3', i > 0 && 'border-surface-sunken border-t')}
                  >
                    <Checkbox checked={on} disabled={already} onChange={(v) => toggle(kb.id, v)} label={kb.name} />
                    <span className='min-w-0 flex-1 truncate font-medium'>{kb.name}</span>
                    <span className='bg-segmented-track text-label rounded-tag px-[7px] py-0.5 font-mono'>{kb.envName}</span>
                    <span className='text-ink-4 w-[84px] text-right text-xs'>
                      {already ? 'already here' : `${kb.docCount} doc${kb.docCount === 1 ? '' : 's'}`}
                    </span>
                  </label>
                );
              })
            )}
          </div>
        )}
        <RadioCard
          mono={false}
          checked={!move}
          onSelect={() => onChange({ mode: 'START_FRESH', knowledgeBaseIds: [] })}
          title='Start fresh'
          description='Nothing moves now. Pick this database in a knowledge base’s settings when you’re ready.'
        />
      </div>
      {move && (
        <WizardCallout tone='warning'>
          Moving re-indexes these knowledge bases. Search keeps using the old store until the new index is ready.
        </WizardCallout>
      )}
      {saveError && (
        <WizardCallout tone='danger' title='Couldn’t save the connection'>
          {saveError}
        </WizardCallout>
      )}
    </div>
  );
}
