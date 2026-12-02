'use client';

import { Icons } from '@/components/icons';
import Link from 'next/link';
import { Button } from 'antd';
import { Mono, StickyBar } from '@/components/platform/ds';

/** Create mode's plain Cancel / Create footer, naming where the create lands. */
export function ToolCreateFooter({
  isPullRequestMode,
  isGitless,
  branchName,
  toolsListHref,
  isPending,
  onSubmit
}: {
  isPullRequestMode: boolean;
  isGitless: boolean;
  branchName: string;
  toolsListHref: string;
  isPending: boolean;
  onSubmit: () => void;
}) {
  return (
    <div className='mt-6 flex items-center gap-3'>
      <span className='text-ink-4 inline-flex flex-1 items-center gap-1.5 text-meta'>
        <Icons.info size={14} />
        {isPullRequestMode ? (
          <>
            <Mono>{branchName}</Mono>&nbsp;is protected, so creating opens a pull request.
          </>
        ) : (
          <>
            {isGitless ? 'Saves to' : 'Creates a commit on'}&nbsp;<Mono>{branchName}</Mono>.
          </>
        )}
      </span>
      <Link href={toolsListHref}>
        <Button>Cancel</Button>
      </Link>
      <Button type='primary' icon={<Icons.add size={15} />} loading={isPending} onClick={onSubmit}>
        {isPullRequestMode ? 'Propose tool' : 'Create tool'}
      </Button>
    </div>
  );
}

/** The dark unsaved-changes bar, shown only while the form differs from the loaded tool. */
export function ToolDirtyBar({
  changedSections,
  isPullRequestMode,
  isGitless,
  branchName,
  isPending,
  onDiscard,
  onSubmit
}: {
  changedSections: string[];
  isPullRequestMode: boolean;
  isGitless: boolean;
  branchName: string;
  isPending: boolean;
  onDiscard: () => void;
  onSubmit: () => void;
}) {
  return (
    <StickyBar className='mt-6'>
      <span className='bg-brand size-2 shrink-0 rounded-full' />
      <span className='min-w-0 flex-1 truncate text-body-lg'>
        Unsaved changes<span className='text-inverse-muted'> · {changedSections.join(', ')}</span>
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
      <button
        type='button'
        onClick={onDiscard}
        disabled={isPending}
        className='text-inverse-foreground/90 hover:text-inverse-foreground px-2 text-body'
      >
        Discard
      </button>
      <Button
        onClick={onSubmit}
        loading={isPending}
        icon={<Icons.arrowRight size={15} />}
        iconPosition='end'
      >
        {isPullRequestMode ? 'Open pull request' : 'Save changes'}
      </Button>
    </StickyBar>
  );
}
