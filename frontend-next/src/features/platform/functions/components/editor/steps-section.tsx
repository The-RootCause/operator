'use client';

/**
 * Steps list: ordered step cards plus the "Add step" type picker. Owns the step-level form
 * updates (rename rewiring, insert-before-trailing-end, move, duplicate).
 */
import * as React from 'react';
import { Dropdown } from 'antd';
import { Icons } from '@/components/icons';
import type { FunctionStepType } from '@/types/platform';
import {
  emptyStep,
  nextStepId,
  STEP_TYPE_HINT,
  STEP_TYPE_LABEL,
  STEP_TYPES,
  uid,
  type FunctionForm,
  type StepForm
} from '../../lib/definition';
import { StepCard, StepTypeTile } from '../step-card';
import { IssueList } from './shared';

type Option = { value: string; label: React.ReactNode };

export function StepsSection({
  form,
  setForm,
  stepIds,
  baseVars,
  stepIssues,
  generalIssues,
  modelOptions,
  modelsLoading,
  toolOptions,
  toolsLoading
}: {
  form: FunctionForm;
  setForm: React.Dispatch<React.SetStateAction<FunctionForm>>;
  stepIds: string[];
  baseVars: string[];
  stepIssues: Record<string, Record<string, string[]>>;
  generalIssues: string[];
  modelOptions: Option[];
  modelsLoading: boolean;
  toolOptions: Option[];
  toolsLoading: boolean;
}) {
  const updateStep = (uidKey: string, p: Partial<StepForm>) =>
    setForm((f) => {
      const current = f.steps.find((s) => s.uid === uidKey);
      if (!current) return f;
      let steps = f.steps.map((s) => (s.uid === uidKey ? { ...s, ...p } : s));
      let startStepId = f.startStepId;
      // Renaming a step id rewires every reference to it (when the old id was unique).
      if (
        p.id !== undefined &&
        current.id &&
        p.id !== current.id &&
        f.steps.filter((s) => s.id === current.id).length === 1
      ) {
        const from = current.id;
        const to = p.id;
        const swap = (v: string) => (v === from ? to : v);
        steps = steps.map((s) => ({
          ...s,
          next: swap(s.next),
          thenTarget: swap(s.thenTarget),
          elseTarget: swap(s.elseTarget),
          default: swap(s.default),
          cases: s.cases.map((c) => ({ ...c, next: swap(c.next) }))
        }));
        startStepId = swap(startStepId);
      }
      return { ...f, steps, startStepId };
    });
  const addStep = (type: FunctionStepType) =>
    setForm((f) => {
      const step = emptyStep(type, nextStepId(type, f.steps));
      // Insert before a trailing `end` step and chain into it, the common case.
      const last = f.steps[f.steps.length - 1];
      if (last && last.type === 'end' && type !== 'end') {
        return { ...f, steps: [...f.steps.slice(0, -1), { ...step, next: last.id }, last] };
      }
      return { ...f, steps: [...f.steps, step] };
    });
  const moveStep = (index: number, delta: -1 | 1) =>
    setForm((f) => {
      const j = index + delta;
      if (j < 0 || j >= f.steps.length) return f;
      const steps = [...f.steps];
      [steps[index], steps[j]] = [steps[j], steps[index]];
      return { ...f, steps };
    });

  return (
    <div className='flex flex-col gap-3'>
      <div className='flex items-center gap-2'>
        <h3 className='text-ink text-sm font-medium'>Steps</h3>
        <span className='bg-sidebar text-ink-3 rounded-full px-1.5 text-caption'>
          {form.steps.length}
        </span>
      </div>
      <IssueList items={generalIssues} />
      {form.steps.map((s, i) => {
        const earlier = form.steps
          .slice(0, i)
          .map((x) => x.id.trim())
          .filter(Boolean);
        return (
          <StepCard
            key={s.uid}
            step={s}
            index={i}
            total={form.steps.length}
            isStart={form.startStepId ? form.startStepId === s.id : i === 0}
            stepIds={stepIds}
            issues={stepIssues[s.uid] ?? {}}
            modelOptions={modelOptions}
            modelsLoading={modelsLoading}
            toolOptions={toolOptions}
            toolsLoading={toolsLoading}
            vars={[...baseVars, ...earlier.map((id) => `steps.${id}`)]}
            onChange={(p) => updateStep(s.uid, p)}
            onChangeType={(type) =>
              updateStep(s.uid, { ...emptyStep(type, s.id), uid: s.uid, next: s.next })
            }
            onMove={(d) => moveStep(i, d)}
            onRemove={() =>
              setForm((f) => ({ ...f, steps: f.steps.filter((x) => x.uid !== s.uid) }))
            }
            onDuplicate={() =>
              setForm((f) => {
                const copy: StepForm = {
                  ...s,
                  uid: uid('s'),
                  id: nextStepId(s.type, f.steps),
                  cases: s.cases.map((c) => ({ ...c, uid: uid('c') }))
                };
                const steps = [...f.steps];
                steps.splice(i + 1, 0, copy);
                return { ...f, steps };
              })
            }
          />
        );
      })}
      <Dropdown
        trigger={['click']}
        menu={{
          items: STEP_TYPES.map((t) => ({
            key: t,
            label: (
              <span className='flex items-center gap-2.5 py-0.5'>
                <StepTypeTile type={t} size={24} />
                <span className='flex flex-col'>
                  <span className='text-ink'>{STEP_TYPE_LABEL[t]}</span>
                  <span className='text-ink-4 text-caption'>{STEP_TYPE_HINT[t]}</span>
                </span>
              </span>
            )
          })),
          onClick: ({ key }) => addStep(key as FunctionStepType)
        }}
      >
        <button
          type='button'
          className='border-border-strong text-ink-3 hover:border-primary-border hover:text-primary-text flex h-11 items-center justify-center gap-1.5 rounded-card border border-dashed text-body transition-colors'
        >
          <Icons.add size={17} />
          Add step
        </button>
      </Dropdown>
    </div>
  );
}
