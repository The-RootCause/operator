'use client';

/**
 * Step 2 — Ranking. Pipeline diagram (vector search → reranker → keep → agent, values
 * live from state), model radio cards, candidates / keep-top numbers and the min-score slider.
 */

import { Icon } from '@/components/icons';
import { Field, FieldLabel, RadioCard, StepHeading, TextInput } from '@/components/platform/connection-wizard/primitives';
import { cn } from '@/lib/utils';
import { ModelIcon } from '@/components/icons/model-icon';
import * as React from 'react';
import type { RerankerModelCard } from '../../types';

const clamp = (v: number) => Math.min(1, Math.max(0, Math.round(v * 100) / 100));
const digits = (v: string) => v.replace(/[^0-9]/g, '').slice(0, 4);

function PipelineBox({ label, value, className }: { label: string; value: string; className: string }) {
  return (
    <div className={cn('flex min-w-0 flex-1 flex-col gap-[3px] rounded-input px-3.5 py-2.5 whitespace-nowrap', className)}>
      <div className='text-label opacity-85'>{label}</div>
      <div className='text-body truncate font-semibold'>{value}</div>
    </div>
  );
}

function PipelineArrow() {
  return <Icon name='arrow_forward' size={18} className='text-ink-6 hidden shrink-0 @lg:block' />;
}

export function RankingPipeline({ candidates, keepTop, minScore }: { candidates: string; keepTop: string; minScore: number }) {
  return (
    // < @lg (the main panel's width) the four boxes form a 2×2 grid instead of a cramped arrow row.
    <div className='bg-card border-border grid grid-cols-2 gap-2 rounded-card border p-3.5 @lg:flex @lg:items-center' aria-label='How results flow'>
      <PipelineBox label='Vector search' value={`${candidates || '–'} results`} className='bg-surface-sunken' />
      <PipelineArrow />
      {/* design: purple rgb(237,234,251)/rgb(62,49,145) — no violet token yet (requested); closest primary tier */}
      <PipelineBox label='Reranker' value='Scores each' className='bg-primary-softer text-primary' />
      <PipelineArrow />
      <PipelineBox
        label='Keep'
        value={`Top ${keepTop || '–'} ≥ ${minScore.toFixed(2)}`}
        className='bg-primary-soft text-primary-text'
      />
      <PipelineArrow />
      <PipelineBox label='Agent' value={`Reads ${keepTop || '–'}`} className='bg-brand-soft text-brand-tile-foreground' />
    </div>
  );
}

/**
 * Score slider: 6px `border` track, primary fill, 18px card thumb with a 2px primary border.
 * Custom `role=slider` so the thumb centre sits exactly at the value (a native range insets it);
 * pointer drag + arrows (±0.01), Page Up/Down (±0.1), Home/End.
 */
export function ScoreSlider({
  value,
  onChange,
  id,
  labelledBy
}: {
  value: number;
  onChange: (v: number) => void;
  id?: string;
  labelledBy?: string;
}) {
  const trackRef = React.useRef<HTMLDivElement>(null);
  const fromPointer = (clientX: number) => {
    const r = trackRef.current?.getBoundingClientRect();
    if (!r || r.width === 0) return;
    onChange(clamp((clientX - r.left) / r.width));
  };
  const pct = `${value * 100}%`;
  return (
    <div
      id={id}
      role='slider'
      tabIndex={0}
      aria-valuemin={0}
      aria-valuemax={1}
      aria-valuenow={value}
      aria-valuetext={value.toFixed(2)}
      aria-labelledby={labelledBy}
      className='group relative -my-1.5 cursor-pointer touch-none py-1.5 outline-none'
      onPointerDown={(e) => {
        e.currentTarget.setPointerCapture(e.pointerId);
        fromPointer(e.clientX);
      }}
      onPointerMove={(e) => {
        if (e.currentTarget.hasPointerCapture(e.pointerId)) fromPointer(e.clientX);
      }}
      onKeyDown={(e) => {
        const step = { ArrowRight: 0.01, ArrowUp: 0.01, ArrowLeft: -0.01, ArrowDown: -0.01, PageUp: 0.1, PageDown: -0.1 }[e.key];
        if (step !== undefined) onChange(clamp(value + step));
        else if (e.key === 'Home') onChange(0);
        else if (e.key === 'End') onChange(1);
        else return;
        e.preventDefault();
      }}
    >
      <div ref={trackRef} className='bg-border relative h-1.5 rounded-full'>
        <div className='bg-primary absolute inset-y-0 left-0 rounded-full' style={{ width: pct }} />
        <div
          className='bg-card border-primary group-focus-visible:ring-focus-ring absolute top-1/2 size-[18px] -translate-x-1/2 -translate-y-1/2 rounded-full border-2 group-focus-visible:ring-3'
          style={{ left: pct }}
        />
      </div>
    </div>
  );
}

export function RankingStep({
  models,
  modelsLoading,
  modelsError,
  model,
  onModel,
  candidates,
  onCandidates,
  candidatesError,
  keepTop,
  onKeepTop,
  keepTopError,
  minScore,
  onMinScore,
  provider
}: {
  models: RerankerModelCard[];
  modelsLoading: boolean;
  modelsError: string | null;
  model: string | null;
  onModel: (id: string) => void;
  candidates: string;
  onCandidates: (v: string) => void;
  candidatesError: string | null;
  keepTop: string;
  onKeepTop: (v: string) => void;
  keepTopError: string | null;
  minScore: number;
  onMinScore: (v: number) => void;
  /** The reranker provider: model cards fall back to its logo when a model has no family mark. */
  provider?: string;
}) {
  return (
    <>
      <StepHeading
        title='How should results be re-ordered?'
        description='The reranker reads each search result next to the question and scores how well it answers it.'
      />
      <div className='flex max-w-[566px] flex-col gap-[22px]'>
        <RankingPipeline candidates={candidates} keepTop={keepTop} minScore={minScore} />

        <div className='flex flex-col gap-2'>
          <FieldLabel>Model</FieldLabel>
          {modelsLoading ? (
            <div className='text-body text-ink-4'>Loading models…</div>
          ) : modelsError ? (
            <div className='text-body text-danger'>{modelsError}</div>
          ) : models.length === 0 ? (
            <div className='text-body text-ink-4'>This provider doesn’t list any models.</div>
          ) : (
            <div role='radiogroup' aria-label='Model' className='grid grid-cols-1 gap-2.5 @md:grid-cols-2'>
              {models.map((m) => (
                <RadioCard
                  key={m.id}
                  checked={model === m.id}
                  onSelect={() => onModel(m.id)}
                  title={
                    <span className='inline-flex min-w-0 items-center gap-2'>
                      <ModelIcon model={m.id} provider={provider} size={16} variant='bare' />
                      <span className='truncate'>{m.id}</span>
                    </span>
                  }
                  description={m.description}
                />
              ))}
            </div>
          )}
        </div>

        <div className='grid grid-cols-1 gap-x-[22px] gap-y-[18px] @md:grid-cols-2'>
          <Field
            label='Candidates to score'
            htmlFor='rr-candidates'
            help='More candidates, better recall, a little slower.'
            error={candidatesError}
          >
            <TextInput
              id='rr-candidates'
              inputMode='numeric'
              value={candidates}
              onChange={(e) => onCandidates(digits(e.target.value))}
              suffix='from vector search'
              invalid={!!candidatesError}
            />
          </Field>
          <Field label='Keep the top' htmlFor='rr-keep' help='What the agent actually reads.' error={keepTopError}>
            <TextInput
              id='rr-keep'
              inputMode='numeric'
              value={keepTop}
              onChange={(e) => onKeepTop(digits(e.target.value))}
              suffix='passages'
              invalid={!!keepTopError}
            />
          </Field>
          <div className='flex flex-col gap-2.5 @md:col-span-2'>
            <div className='text-meta flex justify-between'>
              <span id='rr-min-score-label' className='font-medium'>
                Drop results scoring below
              </span>
              <span className='font-mono'>{minScore.toFixed(2)}</span>
            </div>
            <ScoreSlider value={minScore} onChange={onMinScore} labelledBy='rr-min-score-label' />
            <div className='text-ink-4 text-xs'>
              If nothing passes, the agent says it couldn&apos;t find an answer instead of guessing.
            </div>
          </div>
        </div>
      </div>
    </>
  );
}
