'use client';

/** The function editor's two dialogs: stale-base conflict and delete confirmation. */
import { useRouter } from 'next/navigation';
import { Button, Modal } from 'antd';
import { toast } from 'sonner';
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
import { isStaleBaseError } from '@/features/platform/tools/api/service';
import { mutationErrorMessage } from '@/lib/platform-api/errors';
import type { FunctionDto } from '@/types/platform';
import { useDeleteFunction } from '../../api/mutations';
import { announceChange } from './shared';

export function StaleBaseModal({
  open,
  branchName,
  onClose,
  onLoadLatest
}: {
  open: boolean;
  branchName: string;
  onClose: () => void;
  onLoadLatest: () => void;
}) {
  return (
    <Modal
      open={open}
      title='This function changed since you opened it'
      onCancel={onClose}
      width={480}
      footer={
        <div className='flex justify-end gap-2'>
          <Button onClick={onClose}>Keep editing</Button>
          <Button danger onClick={onLoadLatest}>
            Load latest (discard mine)
          </Button>
        </div>
      }
    >
      <p className='text-ink-3 text-body'>
        Someone saved a newer version on <Mono>{branchName}</Mono>. Copy anything you want to keep
        from the JSON view, then load the latest version.
      </p>
    </Modal>
  );
}

export function DeleteFunctionDialog({
  envId,
  functionId,
  fn,
  branchName,
  isGitless,
  listHref,
  open,
  onOpenChange
}: {
  envId: string;
  functionId: string;
  fn: FunctionDto | undefined;
  branchName: string;
  isGitless: boolean;
  listHref: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  const router = useRouter();
  const deleteFn = useDeleteFunction(envId, functionId);
  return (
    <AlertDialog open={open} onOpenChange={onOpenChange}>
      <AlertDialogContent>
        <AlertDialogHeader>
          <AlertDialogTitle>Delete {fn?.slug}?</AlertDialogTitle>
          <AlertDialogDescription>
            {`This removes ${fn?.slug ?? 'this function'} from ${branchName}${isGitless ? '' : ' (a git change deleting its function.yaml)'}. Its triggers stop firing; past runs stay in the run history.`}
          </AlertDialogDescription>
        </AlertDialogHeader>
        <AlertDialogFooter>
          <AlertDialogCancel>Cancel</AlertDialogCancel>
          <AlertDialogAction
            variant='destructive'
            disabled={deleteFn.isPending}
            onClick={(e) => {
              e.preventDefault();
              deleteFn.mutate(undefined, {
                onSuccess: (result) => {
                  announceChange(result, 'Function deleted');
                  router.push(listHref);
                },
                onError: (err) => {
                  onOpenChange(false);
                  if (isStaleBaseError(err))
                    toast.error(
                      'This function changed since it was loaded — reload and try again.'
                    );
                  else
                    toast.error(
                      mutationErrorMessage(err, "Couldn't delete the function. Try again.")
                    );
                }
              });
            }}
          >
            {deleteFn.isPending ? 'Deleting…' : 'Delete function'}
          </AlertDialogAction>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  );
}
