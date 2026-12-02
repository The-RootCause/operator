'use client';

/** Sticky unsaved-changes bar: test status, where saving lands, Discard/Cancel and Save. */
import Link from 'next/link';
import { Button, Tooltip } from 'antd';
import { Icons } from '@/components/icons';
import { Mono, StickyBar } from '@/components/platform/ds';

export function FunctionSaveBar({
  isCreate,
  passes,
  lastTestFailed,
  isPullRequestMode,
  isGitless,
  branchName,
  listHref,
  isSaving,
  onDiscard,
  onSave
}: {
  isCreate: boolean;
  passes: boolean;
  lastTestFailed: boolean;
  isPullRequestMode: boolean;
  isGitless: boolean;
  branchName: string;
  listHref: string;
  isSaving: boolean;
  onDiscard: () => void;
  onSave: () => void;
}) {
  return (
    <StickyBar className='mt-6 flex-wrap'>
      <span className='bg-brand size-2 shrink-0 rounded-full' />
      <span className='min-w-0 flex-1 truncate text-body-lg'>
        {isCreate ? 'New function' : 'Unsaved changes'}
        <span className='text-inverse-muted'>
          {' · '}
          {passes ? 'tested' : lastTestFailed ? 'last test failed' : 'needs a passing test'}
        </span>
      </span>
      <span className='text-inverse-muted hidden text-meta lg:inline'>
        {isPullRequestMode ? (
          <>
            <Mono className='text-inverse-foreground'>{branchName}</Mono> is protected, so saving
            opens a pull request
          </>
        ) : (
          <>
            {isGitless ? 'Saves to' : 'Saves a commit to'}{' '}
            <Mono className='text-inverse-foreground'>{branchName}</Mono>
          </>
        )}
      </span>
      {isCreate ? (
        <Link
          href={listHref}
          className='text-inverse-foreground/90 hover:text-inverse-foreground px-2 text-body'
        >
          Cancel
        </Link>
      ) : (
        <button
          type='button'
          disabled={isSaving}
          onClick={onDiscard}
          className='text-inverse-foreground/90 hover:text-inverse-foreground px-2 text-body'
        >
          Discard
        </button>
      )}
      <Tooltip
        title={
          passes ? undefined : 'Run a successful test of this exact definition first (test panel).'
        }
      >
        <Button
          onClick={onSave}
          loading={isSaving}
          disabled={!passes}
          icon={<Icons.arrowRight size={15} />}
          iconPosition='end'
        >
          {isPullRequestMode ? 'Open pull request' : isCreate ? 'Create function' : 'Save changes'}
        </Button>
      </Tooltip>
    </StickyBar>
  );
}
