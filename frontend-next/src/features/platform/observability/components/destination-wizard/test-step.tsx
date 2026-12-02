'use client';

/**
 * Step 4 — Test: sends one real test span (`platform.test_span`) to the UNSAVED destination via
 * `POST …/observability-destinations/test`, shows the HTTP result in plain words (401/403 bad key,
 * 404 wrong endpoint, connection refused, TLS…), and where to find the span in the vendor's UI.
 * Save is locked until it passes (409 `test_required` otherwise).
 */

import { Icon } from '@/components/icons';
import { Card, SectionEyebrow, StatusBadge, StepHeading, WizardCallout } from '@/components/platform/connection-wizard/primitives';
import { cn } from '@/lib/utils';
import type * as React from 'react';
import type { ObservabilityTestResult } from '../../api/types';
import { STEP_CREDENTIALS, STEP_DESTINATION, fixStepFor, friendlyResult } from './state';

export function TestStep({
  presetLabel,
  endpoint,
  result,
  running,
  error,
  notice,
  onRunAgain,
  onFix
}: {
  presetLabel: string;
  endpoint: string;
  result: ObservabilityTestResult | null;
  running: boolean;
  error: string | null;
  notice: string | null;
  onRunAgain: () => void;
  onFix: (step: number) => void;
}) {
  const friendly = result ? friendlyResult(result, presetLabel) : null;
  const fixStep = friendly ? fixStepFor(friendly.kind) : null;
  const badge = running ? (
    <StatusBadge tone='neutral'>Sending…</StatusBadge>
  ) : error ? (
    <StatusBadge tone='danger'>Test didn’t run</StatusBadge>
  ) : result ? (
    <StatusBadge tone={result.ok ? 'success' : 'danger'}>
      {result.ok ? `Accepted in ${result.latencyMs} ms` : 'Test failed'}
    </StatusBadge>
  ) : null;
  const lookIn = result?.details?.lookIn ?? null;

  return (
    <div className='flex flex-col gap-5'>
      <StepHeading
        title='Send a test span'
        description={`We send one real span to ${presetLabel} with these settings. Nothing is saved until it’s accepted.`}
        aside={badge}
      />
      {notice && (
        <WizardCallout tone='warning' title='Run the test again' action={<RunAgain onClick={onRunAgain} disabled={running} />}>
          {notice}
        </WizardCallout>
      )}
      {error && (
        <WizardCallout tone='danger' title='The test couldn’t run' action={<RunAgain onClick={onRunAgain} disabled={running} />}>
          {error}
        </WizardCallout>
      )}
      {running && !result && (
        <div className='text-body text-ink-4 flex items-center gap-2'>
          <Icon name='progress_activity' size={17} className='animate-spin' />
          Sending a test span to {presetLabel}…
        </div>
      )}

      {result && friendly && (
        <>
          <Card>
            <Row label='Endpoint'>
              <span className='truncate font-mono text-xs' title={result.details?.endpoint ?? endpoint}>
                {result.details?.endpoint ?? endpoint}
              </span>
            </Row>
            <Row label='Response'>
              <span className={cn('flex min-w-0 items-center gap-1.5', result.ok ? 'text-success-text' : 'text-danger')}>
                <Icon name={result.ok ? 'check_circle' : 'error'} size={17} className='shrink-0' />
                <span className='truncate'>
                  {result.httpStatus != null ? `HTTP ${result.httpStatus}` : result.ok ? 'Exported' : 'No HTTP response'}
                </span>
              </span>
            </Row>
            <Row label='Latency'>
              <span className='font-mono text-xs'>{result.latencyMs} ms</span>
            </Row>
            {result.details?.traceId && (
              <Row label='Trace id'>
                <span className='truncate font-mono text-xs'>{result.details.traceId}</span>
              </Row>
            )}
            {result.message && (
              <Row label='Server said'>
                <span className='text-ink-3 line-clamp-2 text-xs break-all'>{result.message}</span>
              </Row>
            )}
          </Card>

          {result.ok ? (
            <WizardCallout
              tone='info'
              icon='manage_search'
              title={lookIn?.text ?? `Look for a span named ${result.details?.spanName ?? 'platform.test_span'}`}
              action={
                lookIn?.url ? (
                  <a
                    href={lookIn.url}
                    target='_blank'
                    rel='noreferrer'
                    className='bg-card border-border-strong hover:bg-hover-wash text-body flex h-[34px] shrink-0 items-center gap-1.5 rounded-button border px-3 font-medium whitespace-nowrap transition-colors'
                  >
                    Open {presetLabel}
                    <Icon name='open_in_new' size={15} />
                  </a>
                ) : undefined
              }
            >
              The span is called <span className='font-mono text-xs'>{result.details?.spanName ?? 'platform.test_span'}</span>. It can take
              a minute to show up.
            </WizardCallout>
          ) : (
            <WizardCallout
              tone='danger'
              title={friendly.title}
              action={
                fixStep != null ? (
                  <button
                    type='button'
                    onClick={() => onFix(fixStep)}
                    className='bg-card border-danger-border hover:bg-danger-soft text-body flex h-[34px] shrink-0 items-center gap-1.5 rounded-button border px-3 font-medium whitespace-nowrap transition-colors'
                  >
                    {fixStep === STEP_CREDENTIALS ? 'Fix credentials' : fixStep === STEP_DESTINATION ? 'Fix endpoint' : 'Fix'}
                  </button>
                ) : (
                  <RunAgain onClick={onRunAgain} disabled={running} />
                )
              }
            >
              {friendly.hint}
            </WizardCallout>
          )}
        </>
      )}

      {!result && !running && !error && (
        <div className='flex flex-col gap-2'>
          <SectionEyebrow>Ready</SectionEyebrow>
          <div className='text-body text-ink-3'>Run the test to send one span.</div>
        </div>
      )}
    </div>
  );
}

function Row({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <div className='border-surface-sunken text-body flex items-center gap-4 border-t px-4 py-3 first:border-t-0'>
      <span className='text-ink-4 w-[96px] shrink-0'>{label}</span>
      <div className='flex min-w-0 flex-1'>{children}</div>
    </div>
  );
}

export function RunAgain({ onClick, disabled }: { onClick: () => void; disabled?: boolean }) {
  return (
    <button
      type='button'
      onClick={onClick}
      disabled={disabled}
      className='bg-card border-border-strong hover:bg-hover-wash text-body flex h-[34px] shrink-0 items-center gap-1.5 rounded-button border px-3 font-medium whitespace-nowrap transition-colors disabled:opacity-50'
    >
      <Icon name='replay' size={16} />
      Run again
    </button>
  );
}
