'use client';

import { Icons } from '@/components/icons';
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
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useQuery } from '@tanstack/react-query';
import { toast } from 'sonner';
import { useDeleteTool } from '../../api/mutations';
import { toolReachabilityQueryOptions } from '../../api/queries';
import { isStaleBaseError } from '../../api/service';

/**
 * Remove confirm — net new, same shadcn `AlertDialog` + blocking-reachability-gate pattern
 * `agent-form.tsx`'s Remove dialog established (see that file's own dialog for the fuller
 * rationale comment). A tool can be granted to more than one agent, so `reachableVia` is a
 * list here — every entry is its own agent + its own Oracle path, all shown, not just the
 * first. The reachability gate is fetched lazily, only while the dialog is open.
 */
export function DeleteToolDialog({
  orgId,
  projectId,
  envId,
  toolId,
  slug,
  toolsListHref,
  open,
  onOpenChange
}: {
  orgId: string;
  projectId: string;
  envId: string;
  toolId: string;
  slug: string | undefined;
  toolsListHref: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  const router = useRouter();
  const deleteTool = useDeleteTool(envId, toolId);
  const reachabilityQuery = useQuery({
    ...toolReachabilityQueryOptions(envId, toolId),
    enabled: open
  });

  return (
    <AlertDialog open={open} onOpenChange={onOpenChange}>
      <AlertDialogContent>
        <AlertDialogHeader>
          <AlertDialogTitle>Delete {slug}?</AlertDialogTitle>
          <AlertDialogDescription>
            {/* Template literal, not raw JSX text — see `agent-form.tsx`'s Remove dialog for why
                (a real, reproducible whitespace-collapsing bug around an interpolated name). */}
            {`This permanently removes ${slug} from this environment — a real git commit deleting its definition, plus its database row. This can't be undone.`}
          </AlertDialogDescription>
        </AlertDialogHeader>

        {!reachabilityQuery.isLoading &&
          reachabilityQuery.data &&
          reachabilityQuery.data.reachableVia.length > 0 && (
            <div className='border-destructive/50 bg-destructive/5 rounded-input border p-3 text-sm'>
              <p className='text-destructive font-medium'>Still reachable from Oracle</p>
              <p className='text-muted-foreground mt-1'>
                This tool is still granted to{' '}
                {reachabilityQuery.data.reachableVia.length === 1
                  ? 'an agent'
                  : `${reachabilityQuery.data.reachableVia.length} agents`}{' '}
                wired into Oracle&apos;s delegation graph — unlink{' '}
                {reachabilityQuery.data.reachableVia.length === 1 ? 'it' : 'them'} before deleting.
              </p>
              <ul className='mt-2 flex flex-col gap-2'>
                {reachabilityQuery.data.reachableVia.map((via) => (
                  <li key={via.agent.id}>
                    <div className='flex flex-wrap items-center gap-1 font-mono text-xs'>
                      {via.path.map((step, i) => (
                        <span key={step.id} className='flex items-center gap-1'>
                          {i > 0 && (
                            <Icons.chevronRight size={12} className='text-muted-foreground' />
                          )}
                          {step.name}
                        </span>
                      ))}
                    </div>
                    <Link
                      href={`/orgs/${orgId}/projects/${projectId}/env/${envId}/agents/${via.agent.id}`}
                      className='text-xs underline underline-offset-2'
                      // Closes the dialog before navigating — see `agent-form.tsx`'s Remove
                      // dialog's identical `onClick` on its own in-dialog Link for why (without it,
                      // a reproducible "Can't perform a React state update on a component that
                      // hasn't mounted yet." error).
                      onClick={() => onOpenChange(false)}
                    >
                      Open {via.agent.name}&apos;s tool access →
                    </Link>
                  </li>
                ))}
              </ul>
            </div>
          )}
        {!reachabilityQuery.isLoading && reachabilityQuery.isError && (
          <p className='text-destructive text-sm'>
            Couldn&apos;t verify whether this tool is still reachable from Oracle — try again.
          </p>
        )}
        {reachabilityQuery.isLoading && (
          <p className='text-muted-foreground text-sm'>Checking Oracle&apos;s delegation graph…</p>
        )}

        <AlertDialogFooter>
          <AlertDialogCancel>Cancel</AlertDialogCancel>
          <AlertDialogAction
            variant='destructive'
            disabled={deleteTool.isPending || reachabilityQuery.data?.reachableVia.length !== 0}
            onClick={() => {
              deleteTool.mutate(undefined, {
                onSuccess: () => {
                  // No `onOpenChange(false)` here — `router.push` already unmounts this
                  // page on success, same rationale as `agent-form.tsx`'s Remove dialog.
                  toast.success('Tool deleted');
                  router.push(toolsListHref);
                },
                onError: (err) => {
                  if (isStaleBaseError(err)) {
                    toast.error(
                      'This tool changed since it was loaded — reload the page and try again.'
                    );
                  } else {
                    toast.error("Couldn't delete tool. Try again.");
                  }
                  onOpenChange(false);
                }
              });
            }}
          >
            {deleteTool.isPending ? 'Deleting…' : 'Delete tool'}
          </AlertDialogAction>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  );
}
