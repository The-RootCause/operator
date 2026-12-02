'use client';

import { Button, Modal } from 'antd';
import {
  AlertDialog,
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle
} from '@/components/ui/alert-dialog';
import { Mono } from '@/components/platform/ds';
import type { SkillEditor } from './use-skill-editor';

/** The 409 `STALE_BASE` "changed since you opened it" dialog. */
export function SkillStaleDialog({ editor }: { editor: SkillEditor }) {
  const { staleOpen, setStaleOpen, loadLatest, branchName } = editor;
  return (
    <Modal
      open={staleOpen}
      title='This skill changed since you opened it'
      onCancel={() => setStaleOpen(false)}
      width={480}
      footer={
        <div className='flex justify-end gap-2'>
          <Button onClick={() => setStaleOpen(false)}>Keep editing</Button>
          <Button danger onClick={loadLatest}>
            Load latest (discard mine)
          </Button>
        </div>
      }
    >
      <p className='text-ink-3 text-body'>
        Someone saved a newer version on <Mono>{branchName}</Mono>. Copy anything you want to keep,
        then load the latest version.
      </p>
    </Modal>
  );
}

/** Delete confirmation (existing skills only). */
export function SkillDeleteDialog({ editor }: { editor: SkillEditor }) {
  const {
    isCreate,
    deleteOpen,
    setDeleteOpen,
    skill,
    branchName,
    isGitless,
    deleteSkill,
    confirmDelete
  } = editor;
  if (isCreate) return null;
  return (
    <AlertDialog open={deleteOpen} onOpenChange={setDeleteOpen}>
      <AlertDialogContent>
        <AlertDialogHeader>
          <AlertDialogTitle>Delete {skill?.slug}?</AlertDialogTitle>
          <AlertDialogDescription>
            {`This removes ${skill?.slug ?? 'this skill'} from ${branchName}${isGitless ? '' : ' (a git change deleting its folder)'}. Agents that list it stop loading it.`}
          </AlertDialogDescription>
        </AlertDialogHeader>
        <AlertDialogFooter>
          <AlertDialogCancel>Cancel</AlertDialogCancel>
          <AlertDialogAction
            variant='destructive'
            disabled={deleteSkill.isPending}
            onClick={(e) => {
              e.preventDefault();
              confirmDelete();
            }}
          >
            {deleteSkill.isPending ? 'Deleting…' : 'Delete skill'}
          </AlertDialogAction>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  );
}
