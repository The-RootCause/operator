'use client';

/**
 * Step 3 — Test. Question bar (editable question, KB chip, inverse Run), before /
 * after columns, summary callout. No side panel.
 */

import { Icon } from '@/components/icons';
import { SectionEyebrow, StatusBadge, StepHeading, WizardCallout } from '@/components/platform/connection-wizard/primitives';
import { cn } from '@/lib/utils';
import * as React from 'react';
import type { KnowledgeBaseOption } from '../../api/service';
import type { RerankerDropped, RerankerPassage, RerankerTestResult } from '../../types';

function KbChip({
  options,
  value,
  onChange,
  fallback
}: {
  options: KnowledgeBaseOption[];
  value: string | null;
  onChange: (id: string) => void;
  fallback: { name: string; docCount: number } | null;
}) {
  const kb = options.find((o) => o.id === value) ?? fallback;
  const label = kb ? `${kb.name} · ${kb.docCount} docs` : 'No knowledge base';
  return (
    <div className='bg-segmented-track text-meta text-ink-2 relative flex shrink-0 items-center gap-1.5 rounded-nav px-2.5 py-1 whitespace-nowrap'>
      <Icon name='menu_book' size={15} />
      {label}
      {options.length > 1 && (
        <select
          aria-label='Knowledge base to search'
          value={value ?? ''}
          onChange={(e) => onChange(e.target.value)}
          className='absolute inset-0 cursor-pointer opacity-0'
        >
          {options.map((o) => (
            <option key={o.id} value={o.id}>
              {o.name} · {o.envName} · {o.docCount} docs
            </option>
          ))}
        </select>
      )}
    </div>
  );
}

function PassageRow({
  rank,
  title,
  sub,
  score,
  highlight,
  movedBy,
  showMove,
  dropped,
  strongScore
}: {
  rank: React.ReactNode;
  title: string;
  sub: string;
  score: number;
  highlight?: boolean;
  movedBy?: number;
  showMove?: boolean;
  dropped?: boolean;
  strongScore?: boolean;
}) {
  return (
    <div
      className={cn(
        'border-surface-sunken flex items-center gap-3 border-t px-4 py-3 first:border-t-0',
        highlight && 'bg-primary-softer',
        dropped && 'text-ink-5'
      )}
    >
      <span className='text-ink-5 w-4 shrink-0 font-mono text-xs'>{rank}</span>
      <div className='flex min-w-0 flex-1 flex-col gap-0.5'>
        <div className={cn('text-body truncate', dropped ? 'line-through' : 'font-medium')}>{title}</div>
        <div className={cn('truncate text-xs', dropped ? 'text-ink-5' : 'text-ink-4')}>{sub}</div>
      </div>
      {showMove && (
        <span
          className={cn(
            'text-label flex w-[22px] shrink-0 items-center',
            movedBy && movedBy > 0 && 'text-success-text',
            movedBy && movedBy < 0 && 'text-danger'
          )}
        >
          {movedBy ? (
            <>
              <Icon name={movedBy > 0 ? 'arrow_upward' : 'arrow_downward'} size={15} />
              {Math.abs(movedBy)}
            </>
          ) : null}
        </span>
      )}
      <span
        className={cn(
          'shrink-0 font-mono text-xs',
          strongScore ? 'w-[34px] text-right' : '',
          dropped ? 'text-ink-5' : strongScore ? 'font-medium' : 'text-ink-4'
        )}
      >
        {score.toFixed(2)}
      </span>
    </div>
  );
}

function ResultColumn({ eyebrow, children }: { eyebrow: string; children: React.ReactNode }) {
  return (
    <div className='flex min-w-0 flex-col gap-2'>
      <SectionEyebrow>{eyebrow}</SectionEyebrow>
      <div className='bg-card border-border overflow-hidden rounded-card border'>{children}</div>
    </div>
  );
}

export function TestStep({
  question,
  onQuestion,
  questionRef,
  kbOptions,
  knowledgeBaseId,
  onKnowledgeBase,
  onRun,
  running,
  result,
  error,
  notice,
  onAdjust
}: {
  question: string;
  onQuestion: (q: string) => void;
  questionRef: React.RefObject<HTMLInputElement | null>;
  kbOptions: KnowledgeBaseOption[];
  knowledgeBaseId: string | null;
  onKnowledgeBase: (id: string) => void;
  onRun: () => void;
  running: boolean;
  result: RerankerTestResult | null;
  error: string | null;
  notice: string | null;
  onAdjust: () => void;
}) {
  const kb = kbOptions.find((o) => o.id === knowledgeBaseId) ?? null;
  const kbName = result?.knowledgeBase.name ?? kb?.name ?? 'your knowledge base';
  const answerId = result?.after[0]?.chunkId;
  const before = (result?.before ?? []).slice(0, 5);
  const after: RerankerPassage[] = result?.after ?? [];
  const dropped: RerankerDropped[] = result?.dropped ?? [];
  const canRun = !!question.trim() && !!knowledgeBaseId && !running;
  // Backend TestResponse carries `message` on failure (e.g. the provider's 401); not in the TS type yet.
  const failure = result && !result.passed ? ((result as RerankerTestResult & { message?: string | null }).message ?? null) : null;

  const badge = running ? (
    <StatusBadge tone='neutral'>Reranking…</StatusBadge>
  ) : error ? (
    <StatusBadge tone='danger'>Test failed</StatusBadge>
  ) : result ? (
    <StatusBadge tone={result.passed ? 'success' : 'danger'}>
      {result.passed ? `Reranked ${result.rerankedCount} in ${result.latencyMs} ms` : 'Test failed'}
    </StatusBadge>
  ) : null;

  return (
    <div className='flex flex-col gap-5'>
      <StepHeading
        title='Does it pick better passages?'
        description={`Ask something real. We search ${kbName}, then rerank the same results.`}
        aside={badge}
      />

      <form
        className='bg-card border-border flex items-center gap-3 rounded-card border px-4 py-3.5'
        onSubmit={(e) => {
          e.preventDefault();
          if (canRun) onRun();
        }}
      >
        <Icon name='search' size={19} className='text-ink-4 shrink-0' />
        <input
          ref={questionRef}
          aria-label='Question'
          value={question}
          onChange={(e) => onQuestion(e.target.value)}
          placeholder='Ask a question your customers ask'
          className='placeholder:text-ink-5 min-w-0 flex-1 bg-transparent text-sm outline-none'
        />
        <KbChip
          options={kbOptions}
          value={knowledgeBaseId}
          onChange={onKnowledgeBase}
          fallback={result?.knowledgeBase ?? null}
        />
        <button
          type='submit'
          disabled={!canRun}
          className='bg-inverse text-inverse-foreground text-body flex h-[34px] shrink-0 items-center gap-1.5 rounded-button px-3.5 font-medium whitespace-nowrap transition-opacity hover:opacity-90 disabled:cursor-not-allowed disabled:opacity-40'
        >
          <Icon name={running ? 'progress_activity' : 'play_arrow'} size={17} className={running ? 'animate-spin' : undefined} />
          Run
        </button>
      </form>

      {kbOptions.length === 0 && !result && (
        <WizardCallout tone='warning' title='No knowledge base to search'>
          The test searches a knowledge base in this project. Create one first, then come back.
        </WizardCallout>
      )}
      {notice && <WizardCallout tone='danger'>{notice}</WizardCallout>}
      {error && (
        <WizardCallout tone='danger' title='The test didn’t run'>
          {error}
        </WizardCallout>
      )}

      {result && !result.passed ? (
        <WizardCallout tone='danger' title='The test didn&apos;t pass'>
          {failure ?? 'The provider didn’t return scores. Check the key and settings, then run it again.'}
        </WizardCallout>
      ) : result ? (
        <>
          <div className='grid grid-cols-1 gap-3.5 @2xl:grid-cols-2'>
            <ResultColumn eyebrow='Before · vector order'>
              {before.map((p) => (
                <PassageRow
                  key={`${p.rank}-${p.chunkId ?? p.title}`}
                  rank={p.rank}
                  title={p.title}
                  sub={p.source}
                  score={p.score}
                  highlight={!!answerId && p.chunkId === answerId}
                />
              ))}
            </ResultColumn>
            <ResultColumn eyebrow='After · reranked'>
              {after.map((p) => (
                <PassageRow
                  key={`${p.rank}-${p.chunkId ?? p.title}`}
                  rank={p.rank}
                  title={p.title}
                  sub={p.source}
                  score={p.score}
                  highlight={!!answerId && p.chunkId === answerId}
                  movedBy={p.movedBy}
                  showMove
                  strongScore
                />
              ))}
              {dropped.map((d) => (
                <PassageRow
                  key={`dropped-${d.title}-${d.score}`}
                  rank='—'
                  title={d.title}
                  sub={`Dropped · ${d.reason}`}
                  score={d.score}
                  dropped
                  strongScore
                />
              ))}
              {after.length === 0 && dropped.length === 0 && (
                <div className='text-body text-ink-4 px-4 py-3'>Nothing passed the cutoff.</div>
              )}
            </ResultColumn>
          </div>
          <div className='bg-card border-border text-body text-ink-2 flex items-center gap-2.5 rounded-tile border px-4 py-3'>
            <Icon name='lightbulb' size={19} className='text-primary shrink-0' />
            <div className='min-w-0 flex-1'>{result.summary ?? ''}</div>
            <button type='button' onClick={onAdjust} className='text-primary shrink-0 font-medium hover:underline'>
              Adjust ranking
            </button>
          </div>
        </>
      ) : running ? (
        <div className='text-body text-ink-4'>Searching and reranking…</div>
      ) : null}
    </div>
  );
}
