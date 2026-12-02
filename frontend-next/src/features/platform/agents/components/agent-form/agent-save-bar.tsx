'use client';

import { Button } from 'antd';
import { Icons } from '@/components/icons';
import { SaveErrorNote } from './save-error-note';
import type { AgentFormController } from './use-agent-form';

/**
 * The dark sticky Save bar — only rendered by the caller once the form is dirty; lists what
 * changed and states the environment's real write mode.
 */
export function AgentSaveBar({ ctx }: { ctx: AgentFormController }) {
  const {
    saveError,
    setSaveError,
    changedLabels,
    isPullRequestMode,
    branchName,
    isGitless,
    discardChanges,
    isPending,
    form
  } = ctx;
  return (
    <div className='sticky bottom-6 z-10 -mt-1 -mb-[72px] flex flex-col gap-2'>
      {saveError && <SaveErrorNote message={saveError} onDismiss={() => setSaveError(null)} />}
      <div className='bg-inverse text-inverse-foreground shadow-lg flex h-14 items-center gap-2 rounded-card pr-2.5 pl-4 sm:gap-3.5 sm:pl-5'>
        <span className='bg-brand-bright size-2 shrink-0 rounded-full' />
        <span className='min-w-0 flex-1 truncate text-body'>
          {changedLabels.length} unsaved {changedLabels.length === 1 ? 'change' : 'changes'} ·{' '}
          <span className='text-inverse-muted'>{changedLabels.join(', ')}</span>
        </span>
        <span className='text-inverse-muted hidden text-body lg:inline'>
          {isPullRequestMode
            ? `${branchName} is protected, so saving opens a pull request`
            : `${isGitless ? 'Saves to' : 'Saves a commit to'} ${branchName}`}
        </span>
        <button
          type='button'
          onClick={discardChanges}
          disabled={isPending}
          className='text-inverse-muted hover:text-inverse-foreground flex h-9 items-center rounded-button px-3.5 text-body'
        >
          Discard
        </button>
        <Button
          onClick={() => form.handleSubmit()}
          loading={isPending}
          icon={<Icons.arrowRight size={17} />}
          iconPosition='end'
          className='bg-inverse-foreground text-ink h-9 rounded-button border-0 px-4 text-body font-medium'
        >
          {isPullRequestMode ? 'Open pull request' : 'Save changes'}
        </Button>
      </div>
    </div>
  );
}
