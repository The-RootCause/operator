'use client';

/**
 * Step 3 — "Try it before you save". Prompt bar (as the environment's main agent),
 * one reply card per enabled chat model, and the checks table. No side panel on this step.
 */

import { Icon } from '@/components/icons';
import {
  Card,
  StatusBadge,
  StepHeading,
  WizardCallout
} from '@/components/platform/connection-wizard/primitives';
import type {
  ModelTestReply,
  ModelTestResult,
  TestCheck
} from '@/features/platform/connections/types';
import { cn } from '@/lib/utils';
import { ModelIcon } from '@/components/icons/model-icon';

export function TestStep({
  agentName,
  prompt,
  onPromptChange,
  onRun,
  running,
  result,
  stale,
  error,
  notice,
  provider
}: {
  agentName: string | null;
  prompt: string;
  onPromptChange: (v: string) => void;
  onRun: () => void;
  running: boolean;
  result: ModelTestResult | null;
  /** The draft changed since `result` ran. */
  stale: boolean;
  error: string | null;
  /** 409 `test_required` message from a save attempt. */
  notice: string | null;
  /** The connection's provider: reply cards fall back to its logo when a model has no family mark. */
  provider?: string;
}) {
  const failed = result ? result.checksTotal - result.checksPassed : 0;
  const badge = running ? (
    <StatusBadge tone='neutral'>Running checks…</StatusBadge>
  ) : result && !stale ? (
    result.passed ? (
      <StatusBadge tone='success'>
        {result.checksPassed} of {result.checksTotal} checks passed
      </StatusBadge>
    ) : (
      <StatusBadge tone='danger'>
        {failed} check{failed === 1 ? '' : 's'} failed
      </StatusBadge>
    )
  ) : undefined;

  return (
    <>
      <StepHeading
        title='Try it before you save'
        description={
          agentName
            ? `Runs with ${agentName}'s instructions and tools, so you see how it will really behave.`
            : 'Runs a plain prompt against each chat model you turned on.'
        }
        aside={badge}
      />

      <div className='-mt-0.5 flex flex-col gap-5'>
        {notice && (
          <WizardCallout tone='warning' title='Test again to save'>
            {notice}
          </WizardCallout>
        )}

        <div className='bg-card border-border flex items-center gap-3 rounded-card border px-4 py-3.5'>
          <Icon name='chat' size={19} className='text-ink-4 shrink-0' />
          <input
            aria-label='Test prompt'
            value={prompt}
            onChange={(e) => onPromptChange(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && !running) onRun();
            }}
            className='placeholder:text-ink-5 min-w-0 flex-1 bg-transparent text-sm outline-none'
            placeholder='Ask something your users would ask'
            spellCheck={false}
          />
          {agentName && (
            <span className='bg-segmented-track text-ink-2 text-meta flex shrink-0 items-center gap-1.5 rounded-nav px-2.5 py-1'>
              <Icon name='hub' size={15} className='text-brand' />
              As {agentName}
            </span>
          )}
          <button
            type='button'
            onClick={onRun}
            disabled={running}
            className='bg-inverse text-inverse-foreground text-body flex h-[34px] shrink-0 items-center gap-1.5 rounded-button px-3.5 font-medium whitespace-nowrap transition-opacity hover:opacity-90 disabled:cursor-not-allowed disabled:opacity-60'
          >
            <Icon
              name={running ? 'progress_activity' : 'play_arrow'}
              size={17}
              className={cn(running && 'animate-spin')}
            />
            {running ? 'Running…' : result ? 'Run again' : 'Run'}
          </button>
        </div>

        {result?.toolExecution === 'LIVE' && (
          <div className='text-ink-4 -mt-2 flex items-center gap-1.5 text-xs'>
            <Icon name='info' size={14} />
            Tools run for real during the test
            {result.environmentName ? `, in ${result.environmentName}` : ''}.
          </div>
        )}

        {error && !running && (
          <WizardCallout tone='danger' title='The test couldn’t run'>
            {error}
          </WizardCallout>
        )}

        {running && !result && (
          <div className='text-body text-ink-4'>Sending the prompt to each model…</div>
        )}

        {result && (
          <div className={cn('flex flex-col gap-5', (running || stale) && 'opacity-50')}>
            {stale && !running && (
              <div className='text-body text-ink-4'>
                You changed the setup since this run. Run it again to continue.
              </div>
            )}
            {result.replies.length > 0 && (
              <div className='grid grid-cols-1 gap-3.5 @2xl:grid-cols-2'>
                {result.replies.map((r) => (
                  <ReplyCard key={r.modelId} reply={r} provider={provider} />
                ))}
              </div>
            )}
            <ChecksCard checks={result.checks} />
          </div>
        )}
      </div>
    </>
  );
}

function ReplyCard({ reply, provider }: { reply: ModelTestReply; provider?: string }) {
  return (
    <div className='bg-card border-border flex flex-col overflow-hidden rounded-card border'>
      <div className='border-surface-sunken text-meta flex items-center gap-2 border-b px-4 py-2.5'>
        <ModelIcon model={reply.modelId} provider={provider} size={18} variant='bare' />
        <span className='truncate font-mono font-medium'>{reply.modelId}</span>
        {reply.isDefault && (
          <span className='bg-primary-soft text-primary-text text-caption rounded-tag px-1.5 py-px'>
            default
          </span>
        )}
        <div className='flex-1' />
        {reply.error ? (
          <span className='text-danger text-label flex shrink-0 items-center gap-1'>
            <Icon name='error' size={15} />
            Failed
          </span>
        ) : (
          <span className='text-ink-4 text-label shrink-0 font-mono'>
            {[
              reply.latencyMs != null ? `${reply.latencyMs} ms` : null,
              reply.inputTokens != null && reply.outputTokens != null
                ? `${reply.inputTokens} → ${reply.outputTokens} tok`
                : null
            ]
              .filter(Boolean)
              .join(' · ')}
          </span>
        )}
      </div>
      <div className='text-body flex flex-col gap-2.5 px-4 py-3.5 leading-prose'>
        {(reply.toolCalls ?? []).map((t, i) => {
          const invalid = t.validArguments === false || t.argsValid === false;
          return (
            <div
              key={`${t.name}-${i}`}
              title={invalid ? 'Arguments didn’t match the tool’s schema' : undefined}
              className={cn(
                'flex items-center gap-2 rounded-nav px-2.5 py-1.5 font-mono text-xs leading-prose',
                invalid ? 'bg-danger-soft text-danger-text' : 'bg-surface-sunken text-ink-2'
              )}
            >
              <Icon
                name={invalid ? 'error' : 'construction'}
                size={15}
                className={cn('shrink-0', invalid ? 'text-danger' : 'text-primary')}
              />
              <span className='truncate'>
                {t.name}({t.argsPreview})
              </span>
            </div>
          );
        })}
        {reply.error ? (
          <div className='text-danger-text'>{reply.error}</div>
        ) : (
          reply.text && <div>{reply.text}</div>
        )}
      </div>
    </div>
  );
}

function ChecksCard({ checks }: { checks: TestCheck[] }) {
  return (
    <Card>
      <div className='bg-surface-subtle text-ink-5 text-caption tracking-eyebrow px-4 py-2.5 font-medium uppercase'>
        Checks
      </div>
      <div className='text-body grid grid-cols-[28px_minmax(0,1fr)] items-center @md:grid-cols-[28px_minmax(0,1fr)_183.8px]'>
        {checks.map((c) => (
          <div key={c.key} className='contents'>
            <div className='border-surface-sunken flex h-full items-center border-t py-[12.5px] pl-4'>
              <Icon
                name={c.ok ? 'check_circle' : 'error'}
                size={18}
                className={cn('shrink-0', c.ok ? 'text-success' : 'text-danger')}
              />
            </div>
            <div
              className={cn(
                'border-surface-sunken flex h-full flex-col justify-center border-t px-3 py-[11px]',
                !c.ok && 'text-danger-text'
              )}
            >
              {c.label}
              {/* Failure reasons are sentences ("Could not reach …"): show them in full under the label. */}
              {!c.ok && c.detail && <div className='text-danger mt-0.5 text-xs'>{c.detail}</div>}
            </div>
            <div className='border-surface-sunken text-ink-4 text-label hidden h-full min-w-0 items-center border-t px-4 py-[11px] font-mono @md:flex'>
              <span className='truncate'>{c.ok ? c.detail : null}</span>
            </div>
          </div>
        ))}
      </div>
    </Card>
  );
}
