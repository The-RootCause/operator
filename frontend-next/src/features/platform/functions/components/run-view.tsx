'use client';

/**
 * Function run rendering, shared by the editor's test panel, the Runs tab, and the conversation
 * view: status pill, the run's output/error, and the per-step trace timeline (status, duration,
 * tokens, DRY badge, expandable input/output/error).
 */
import * as React from 'react';
import { useQuery } from '@tanstack/react-query';
import { Modal, Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import { Mono, Pill } from '@/components/platform/ds';
import { StatePill, JsonDark } from '@/features/platform/conversations/components/conversation-ui';
import { formatDateTime, formatMs } from '@/features/platform/conversations/lib/format';
import { getErrorMessage } from '@/lib/platform-api/errors';
import { cn } from '@/lib/utils';
import type {
  FunctionRunDto,
  FunctionRunStatus,
  FunctionStepStatus,
  FunctionStepTrace
} from '@/types/platform';
import { functionRunQueryOptions } from '../api/queries';
import { STEP_TYPE_LABEL } from '../lib/definition';

const RUN_TONE: Record<FunctionRunStatus, 'success' | 'danger' | 'primary' | 'neutral'> = {
  SUCCEEDED: 'success',
  FAILED: 'danger',
  RUNNING: 'primary',
  SKIPPED: 'neutral'
};

const RUN_LABEL: Record<FunctionRunStatus, string> = {
  SUCCEEDED: 'Succeeded',
  FAILED: 'Failed',
  RUNNING: 'Running',
  SKIPPED: 'Skipped'
};

export function RunStatusPill({ status }: { status: FunctionRunStatus }) {
  const icon =
    status === 'SUCCEEDED' ? (
      <Icons.circleCheck size={14} />
    ) : status === 'FAILED' ? (
      <Icons.alertCircle size={14} />
    ) : status === 'RUNNING' ? (
      <Icons.spinner size={14} className='animate-spin' />
    ) : (
      <Icons.circleDot size={14} />
    );
  return (
    <StatePill tone={RUN_TONE[status] ?? 'neutral'} icon={icon}>
      {RUN_LABEL[status] ?? status}
    </StatePill>
  );
}

const STEP_DOT: Record<FunctionStepStatus, string> = {
  SUCCEEDED: 'bg-success',
  FAILED: 'bg-destructive',
  SKIPPED: 'bg-ink-6',
  DRY: 'bg-warning'
};

export function triggerLabel(trigger: string): string {
  switch (trigger) {
    case 'manual':
      return 'Manual';
    case 'conversation.started':
      return 'Conversation started';
    case 'turn.started':
      return 'Turn started';
    case 'transcript.ended':
      return 'Transcript ended';
    case 'transcript.timeout':
      return 'Transcript timed out';
    case 'handoff.ended':
      return 'Handoff ended';
    default:
      return trigger || '—';
  }
}

function totalTokens(steps: FunctionStepTrace[]) {
  let input = 0;
  let output = 0;
  for (const s of steps) {
    input += s.usage?.inputTokens ?? 0;
    output += s.usage?.outputTokens ?? 0;
  }
  return { input, output };
}

/** The whole run: summary line, error, output, step trace. */
export function RunView({ run, compact = false }: { run: FunctionRunDto; compact?: boolean }) {
  const steps = run.steps ?? [];
  const tokens = totalTokens(steps);
  return (
    <div className='flex min-w-0 flex-col gap-4'>
      <div className='text-ink-3 flex flex-wrap items-center gap-x-4 gap-y-1.5 text-meta'>
        <RunStatusPill status={run.status} />
        {run.durationMs != null && (
          <span className='flex items-center gap-1'>
            <Icons.timer size={15} />
            {formatMs(run.durationMs)}
          </span>
        )}
        <span className='flex items-center gap-1'>
          <Icons.bolt size={15} />
          {triggerLabel(run.trigger)}
        </span>
        {(tokens.input > 0 || tokens.output > 0) && (
          <span
            className='flex items-center gap-1'
            title='Input / output tokens across all LLM steps'
          >
            <Icons.token size={15} />
            {tokens.input.toLocaleString()} / {tokens.output.toLocaleString()} tok
          </span>
        )}
        {!compact && run.startedAt && (
          <span className='flex items-center gap-1'>
            <Icons.clock size={15} />
            {formatDateTime(run.startedAt)}
          </span>
        )}
        {!compact && run.sourceCommitSha && (
          <span className='flex items-center gap-1' title={run.sourceCommitSha}>
            <Icons.commit size={15} />
            <Mono>{run.sourceCommitSha.slice(0, 7)}</Mono>
          </span>
        )}
      </div>

      {run.error && (
        <div className='border-danger-border bg-danger-soft text-danger-text rounded-input border px-3 py-2 font-mono text-xs break-words whitespace-pre-wrap'>
          {run.error}
        </div>
      )}

      {run.status !== 'RUNNING' && run.output !== undefined && run.output !== null && (
        <div className='flex flex-col gap-1.5'>
          <div className='ap-eyebrow'>Output</div>
          <JsonDark value={run.output} maxHeight={260} />
        </div>
      )}

      <div className='flex flex-col gap-1.5'>
        <div className='ap-eyebrow'>Steps · {steps.length}</div>
        {steps.length === 0 ? (
          <div className='text-ink-4 text-body'>
            {run.status === 'RUNNING' ? 'Waiting for the first step…' : 'No steps executed.'}
          </div>
        ) : (
          <ol className='border-border flex flex-col rounded-input border'>
            {steps.map((s, i) => (
              <StepTraceRow
                key={`${s.stepId}-${i}`}
                step={s}
                first={i === 0}
                defaultOpen={s.status === 'FAILED'}
              />
            ))}
          </ol>
        )}
      </div>
    </div>
  );
}

function StepTraceRow({
  step,
  first,
  defaultOpen
}: {
  step: FunctionStepTrace;
  first: boolean;
  defaultOpen: boolean;
}) {
  const [open, setOpen] = React.useState(defaultOpen);
  const typeLabel = STEP_TYPE_LABEL[step.type as keyof typeof STEP_TYPE_LABEL] ?? step.type;
  return (
    <li className={cn('min-w-0', !first && 'border-border border-t')}>
      <button
        type='button'
        onClick={() => setOpen((o) => !o)}
        aria-expanded={open}
        className='hover:bg-hover-wash flex w-full min-w-0 items-center gap-2.5 px-3 py-2 text-left transition-colors'
      >
        <span
          className={cn('size-2 shrink-0 rounded-full', STEP_DOT[step.status] ?? 'bg-ink-6')}
          title={step.status}
        />
        <Mono className='text-ink truncate font-medium'>{step.stepId}</Mono>
        <span className='bg-surface-sunken text-ink-3 rounded-tag shrink-0 px-1.5 text-caption'>
          {typeLabel}
        </span>
        {step.status === 'DRY' && (
          <Pill tone='warning' shape='badge' className='h-[18px]'>
            DRY
          </Pill>
        )}
        {step.status === 'FAILED' && (
          <Pill tone='danger' shape='badge' className='h-[18px]'>
            Failed
          </Pill>
        )}
        {step.status === 'SKIPPED' && (
          <Pill tone='neutral' shape='badge' className='h-[18px]'>
            Skipped
          </Pill>
        )}
        <span className='flex-1' />
        {step.usage && (
          <span
            className='text-ink-4 hidden shrink-0 font-mono text-caption sm:inline'
            title='Input / output tokens'
          >
            {step.usage.inputTokens}/{step.usage.outputTokens} tok
          </span>
        )}
        <span className='text-ink-4 shrink-0 font-mono text-caption'>
          {formatMs(step.durationMs)}
        </span>
        <Icons.chevronDown
          size={16}
          className={cn('text-ink-5 shrink-0 transition-transform', open && 'rotate-180')}
        />
      </button>
      {open && (
        <div className='flex flex-col gap-2.5 px-3 pb-3'>
          {step.error && (
            <div className='border-danger-border bg-danger-soft text-danger-text rounded-input border px-3 py-2 font-mono text-xs break-words whitespace-pre-wrap'>
              {step.error}
            </div>
          )}
          {step.input !== undefined && step.input !== null && (
            <div className='flex flex-col gap-1'>
              <div className='ap-eyebrow'>Input</div>
              <JsonDark value={step.input} maxHeight={220} />
            </div>
          )}
          {step.output !== undefined && step.output !== null && (
            <div className='flex flex-col gap-1'>
              <div className='ap-eyebrow'>Output</div>
              <JsonDark value={step.output} maxHeight={220} />
            </div>
          )}
          {step.usage && (
            <div className='text-ink-4 font-mono text-caption sm:hidden'>
              {step.usage.inputTokens} in / {step.usage.outputTokens} out tokens
            </div>
          )}
        </div>
      )}
    </li>
  );
}

/** Loads one stored run (`GET /function-runs/{id}`, polling while RUNNING) and renders it. */
export function RunDetail({ runId }: { runId: string }) {
  const { data: run, error, isLoading } = useQuery(functionRunQueryOptions(runId));
  if (isLoading) return <Skeleton active paragraph={{ rows: 6 }} />;
  if (error || !run)
    return (
      <div className='text-danger-text text-body'>
        {getErrorMessage(error, "Couldn't load this run.")}
      </div>
    );
  return <RunView run={run} />;
}

/** 720 modal holding `RunDetail` — the "run detail" surface (drawers are retired in this tree). */
export function RunDetailModal({
  runId,
  title,
  onClose,
  footer
}: {
  runId: string | null;
  title?: React.ReactNode;
  onClose: () => void;
  footer?: React.ReactNode;
}) {
  return (
    <Modal
      open={!!runId}
      onCancel={onClose}
      title={title ?? 'Function run'}
      footer={footer ?? null}
      width={720}
      destroyOnHidden
      styles={{ body: { maxHeight: '70vh', overflowY: 'auto' } }}
    >
      {runId && <RunDetail runId={runId} />}
    </Modal>
  );
}
