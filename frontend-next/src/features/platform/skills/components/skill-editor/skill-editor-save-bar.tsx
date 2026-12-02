'use client';

import Link from 'next/link';
import { Button } from 'antd';
import { Icons } from '@/components/icons';
import { Mono, StickyBar } from '@/components/platform/ds';
import type { SkillEditor } from './use-skill-editor';

/** Sticky save bar, shown while the form is dirty (always on create). */
export function SkillEditorSaveBar({ editor }: { editor: SkillEditor }) {
  const {
    isDirty,
    isCreate,
    showLocal,
    localIssues,
    isPullRequestMode,
    branchName,
    isGitless,
    listHref,
    isSaving,
    discard,
    save
  } = editor;
  if (!isDirty) return null;
  return (
    <StickyBar className='mt-6 flex-wrap'>
      <span className='bg-brand size-2 shrink-0 rounded-full' />
      <span className='min-w-0 flex-1 truncate text-body-lg'>
        {isCreate ? 'New skill' : 'Unsaved changes'}
        {showLocal && localIssues.length > 0 && (
          <span className='text-inverse-muted'>
            {' · '}
            {localIssues.length} {localIssues.length === 1 ? 'issue' : 'issues'}
          </span>
        )}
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
          onClick={discard}
          className='text-inverse-foreground/90 hover:text-inverse-foreground px-2 text-body'
        >
          Discard
        </button>
      )}
      <Button
        onClick={save}
        loading={isSaving}
        icon={<Icons.arrowRight size={15} />}
        iconPosition='end'
      >
        {isPullRequestMode ? 'Open pull request' : isCreate ? 'Create skill' : 'Save changes'}
      </Button>
    </StickyBar>
  );
}
