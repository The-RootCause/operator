'use client';

import { Icons } from '@/components/icons';
import type { ModelConfigEditor } from './use-model-config-editor';

/** 6. Connection test — an inline result callout. */
export function ConnectionTestPanel({ editor }: { editor: ModelConfigEditor }) {
  const {
    testFailed,
    testPassed,
    testResult,
    isTestStale,
    testPayload,
    testConnection,
    handleTest,
    providerLabel
  } = editor;
  return testFailed ? (
    <div className='bg-danger-soft text-danger-text flex gap-2.5 rounded-input p-3 text-body'>
      <Icons.alertCircle size={19} className='shrink-0' />
      <div className='flex min-w-0 flex-1 flex-col gap-[3px]'>
        <div className='font-semibold'>{providerLabel} couldn&apos;t connect</div>
        <div className='leading-normal break-words'>{testResult?.message}</div>
      </div>
      <TestLink
        onClick={handleTest}
        disabled={!testPayload}
        pending={testConnection.isPending}
        label='Test again'
      />
    </div>
  ) : testPassed ? (
    <div className='bg-success-soft text-success-text flex items-center gap-2.5 rounded-input p-3 text-body'>
      <Icons.circleCheck size={19} className='shrink-0' />
      <div className='flex-1 font-semibold'>
        Connected{testResult?.latencyMs != null ? ` · ${testResult.latencyMs} ms` : ''}
      </div>
      <TestLink
        onClick={handleTest}
        disabled={!testPayload}
        pending={testConnection.isPending}
        label='Test again'
      />
    </div>
  ) : (
    <div className='bg-surface-subtle text-ink-3 flex items-center gap-2.5 rounded-input px-3 py-2.5 text-body'>
      <Icons.plug size={18} className='text-ink-4 shrink-0' />
      <div className='flex-1'>
        {testResult && isTestStale
          ? 'Settings changed since the last test.'
          : testPayload
            ? 'Not tested yet.'
            : 'Fill in provider, model and key to test the connection.'}
      </div>
      <TestLink
        onClick={handleTest}
        disabled={!testPayload}
        pending={testConnection.isPending}
        label='Test connection'
      />
    </div>
  );
}

function TestLink({
  onClick,
  disabled,
  pending,
  label
}: {
  onClick: () => void;
  disabled: boolean;
  pending: boolean;
  label: string;
}) {
  return (
    <button
      type='button'
      onClick={onClick}
      disabled={disabled || pending}
      className='shrink-0 self-start text-meta whitespace-nowrap underline underline-offset-2 disabled:cursor-not-allowed disabled:no-underline disabled:opacity-60'
    >
      {pending ? 'Testing…' : label}
    </button>
  );
}
