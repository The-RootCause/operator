'use client';

import Link from 'next/link';
import { toast } from 'sonner';
import { Modal } from 'antd';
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
import { StaleSaveDialog } from '@/components/platform/stale-save-dialog';
import { agentKeys } from '../../api/queries';
import { getAgent, StaleBaseConflictError } from '../../api/service';
import type { Agent } from '@/types/platform';
import { ChatWindow } from './lazy-fields';
import type { AgentFormController } from './use-agent-form';

/** The optimistic-concurrency (stale-base) conflict dialog for a rejected Save. */
export function AgentStaleSaveDialog({ ctx }: { ctx: AgentFormController }) {
  const {
    staleBaseInfo,
    isGitless,
    staleSaveFields,
    initialValues,
    envId,
    agentId,
    setStaleBaseInfo,
    queryClient,
    form
  } = ctx;
  return (
    <StaleSaveDialog
      entityLabel='agent'
      conflict={staleBaseInfo}
      isGitless={isGitless}
      fields={staleSaveFields}
      base={staleBaseInfo ? initialValues : null}
      mine={staleBaseInfo?.mine ?? null}
      loadCurrent={async () => {
        // Straight from the service, not the query cache: refreshing the cached agent would
        // remount the form with the server version and wipe the edits being compared.
        const current = await getAgent(envId, agentId);
        return {
          name: current.name ?? '',
          description: current.description ?? '',
          instructionsText: current.instructionsText ?? '',
          modelConfigId: current.modelConfigId ?? ''
        };
      }}
      onClose={() => setStaleBaseInfo(null)}
      onRefresh={async () => {
        setStaleBaseInfo(null);
        // Refresh must REPLACE the stale edits with the saved version (as the dialog promises).
        // Only invalidating the query updated `agent.sourceBlobSha` (the save base) while the form
        // kept the user's stale values, so the next Save passed the stale-base check and silently
        // overwrote the other tab's change (round-3 verification finding).
        const current = await getAgent(envId, agentId);
        queryClient.setQueryData(agentKeys.detail(envId, agentId), current);
        form.setFieldValue('name', current.name ?? '');
        form.setFieldValue('description', current.description ?? '');
        form.setFieldValue('instructionsText', current.instructionsText ?? '');
        form.setFieldValue('modelConfigId', current.modelConfigId ?? '');
        void queryClient.invalidateQueries({ queryKey: agentKeys.detail(envId, agentId) });
      }}
    />
  );
}

/**
 * Remove confirm — deleting an agent cascades (DB-level ON DELETE CASCADE) to its entire
 * conversation history, a real, meaningfully destructive side effect, so the count is surfaced
 * explicitly here (fetched lazily via `conversationCountQuery`, only while this dialog is open)
 * rather than left as a silent side effect the user discovers later. Unlike the stale-base dialog
 * above, this one is user-dismissable (`onOpenChange`/`AlertDialogCancel`) since declining to
 * delete isn't an error state.
 */
export function DeleteAgentDialog({ ctx, agent }: { ctx: AgentFormController; agent: Agent }) {
  const {
    removeDialogOpen,
    setRemoveDialogOpen,
    isGitless,
    conversationCountQuery,
    reachabilityQuery,
    base,
    parentAgentId,
    deleteAgent,
    router
  } = ctx;
  return (
    <AlertDialog open={removeDialogOpen} onOpenChange={setRemoveDialogOpen}>
      <AlertDialogContent>
        <AlertDialogHeader>
          <AlertDialogTitle>Delete {agent.name}?</AlertDialogTitle>
          <AlertDialogDescription>
            {/* A single JS string, not raw multi-line JSX text — JSX's cross-line whitespace
                collapsing silently ate the space right after {agent.name} here (rendered as
                "Helperfrom"), a real, reproducible SWC/JSX-transform
                quirk, not a one-off. A template literal sidesteps the whole collapsing algorithm. */}
            {`This permanently removes ${agent.name} from this environment${isGitless ? '' : ' — a real git commit deleting its definition, plus its database row'}. This can't be undone.`}
            {conversationCountQuery.data !== undefined && conversationCountQuery.data > 0 && (
              <>
                <br />
                <span className='font-medium text-destructive'>
                  This will also permanently delete {conversationCountQuery.data} conversation
                  {conversationCountQuery.data === 1 ? '' : 's'} with this agent.
                </span>
              </>
            )}
          </AlertDialogDescription>
        </AlertDialogHeader>

        {/* The blocking reachability gate — deliberately not an informational warning
            like the conversation-count note above, an actual disabled confirm action while
            `reachable` is true. Shows the exact main-agent→...→this-agent path (name-separated by a
            chevron) plus a fast link to the immediate parent's Subagents page — the one place
            the wiring can actually be removed — since `path`'s second-to-last entry is always
            that immediate parent (Oracle itself, when the path has only one hop past Oracle). */}
        {!reachabilityQuery.isLoading &&
          reachabilityQuery.data?.reachable &&
          reachabilityQuery.data.path && (
            <div className='border-destructive/50 bg-destructive/5 rounded-input border p-3 text-sm'>
              <p className='text-destructive font-medium'>Still reachable from Oracle</p>
              <p className='text-muted-foreground mt-1'>
                This agent is still wired into Oracle&apos;s delegation graph — unlink it before
                deleting.
              </p>
              <div className='mt-2 flex flex-wrap items-center gap-1 font-mono text-xs'>
                {reachabilityQuery.data.path.map((step, i) => (
                  <span key={step.id} className='flex items-center gap-1'>
                    {i > 0 && <Icons.chevronRight size={12} className='text-muted-foreground' />}
                    {step.name}
                  </span>
                ))}
              </div>
              <Link
                href={`${base}/${reachabilityQuery.data.path[reachabilityQuery.data.path.length - 2]?.id ?? parentAgentId}/subagents`}
                className='mt-2 inline-block text-xs underline underline-offset-2'
                // Closes the dialog before navigating — leaving `removeDialogOpen` true while
                // this link's own click-triggered navigation unmounts the whole page raced
                // Radix's close-transition state update against that unmount (without this: "Can't
                // perform a React state update on a component that hasn't mounted yet."), the
                // same class of bug the delete-success path below already had to work around,
                // just the opposite fix — there navigating away is what's unconditional and
                // closing first was the bug; here the click is what should trigger a clean close.
                onClick={() => setRemoveDialogOpen(false)}
              >
                Manage subagents →
              </Link>
            </div>
          )}
        {!reachabilityQuery.isLoading && reachabilityQuery.isError && (
          <p className='text-destructive text-sm'>
            Couldn&apos;t verify whether this agent is still reachable from Oracle — try again.
          </p>
        )}
        {reachabilityQuery.isLoading && (
          <p className='text-muted-foreground text-sm'>Checking Oracle&apos;s delegation graph…</p>
        )}

        <AlertDialogFooter>
          <AlertDialogCancel>Cancel</AlertDialogCancel>
          <AlertDialogAction
            variant='destructive'
            disabled={
              deleteAgent.isPending ||
              conversationCountQuery.isLoading ||
              reachabilityQuery.data?.reachable !== false
            }
            onClick={() => {
              deleteAgent.mutate(undefined, {
                onSuccess: () => {
                  // No `setRemoveDialogOpen(false)` here, unlike the error branch below —
                  // `router.push` already unmounts this whole page on success, so closing the
                  // dialog first is unnecessary and was the actual cause of a real "Can't
                  // perform a React state update on a component that hasn't mounted yet."
                  // console error: calling it from a shared `onSettled` raced the
                  // dialog's own close-transition state update against the navigation-triggered
                  // unmount. Only the error path (where the page stays put) still needs it.
                  toast.success('Agent deleted');
                  router.push(base);
                },
                onError: (err) => {
                  if (err instanceof StaleBaseConflictError) {
                    toast.error(
                      'This agent changed since it was loaded — reload the page and try again.'
                    );
                  } else {
                    toast.error("Couldn't delete agent. Try again.");
                  }
                  setRemoveDialogOpen(false);
                }
              });
            }}
          >
            {deleteAgent.isPending ? 'Deleting…' : 'Delete agent'}
          </AlertDialogAction>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  );
}

/**
 * Chat as a Modal, not a full-page navigation, so it opens alongside the editor — a Modal rather
 * than a side sheet, consistent with the rest of the app. Wide (`width={720}`, wider than a plain form needs) with an explicit
 * `height: '70vh'` on the body — a Drawer's natural full-viewport height was doing real work for
 * `ChatWindow`'s internal `flex-1 overflow-auto` message list (which needs a bounded ancestor
 * height to scroll instead of growing indefinitely); a Modal has no such implicit height, so one is
 * set explicitly here instead. `overflow: 'hidden'` on the body itself (not `overflowY: 'auto'`) is
 * deliberate — `ChatWindow` already manages its own internal scroll region (header + composer stay
 * fixed, only the message list scrolls), so the body itself must NOT also scroll or it
 * double-scrolls. Was a dedicated `.../agents/[agentId]/chat` route wrapping the same `ChatWindow`;
 * that route is now removed, this Modal is the only way to open it. Only rendered for a
 * non-subagent — see the Chat/"Chat with <parent>" button in the header.
 */
export function AgentChatModal({ ctx, agent }: { ctx: AgentFormController; agent: Agent }) {
  const { chatOpen, setChatOpen, chatComposerRef, envId, agentId } = ctx;
  return (
    <Modal
      title={`Chat — ${agent.name}`}
      width={720}
      open={chatOpen}
      onCancel={() => setChatOpen(false)}
      // Focus the composer, not the Close button antd focuses by default.
      afterOpenChange={(open) => {
        if (open) chatComposerRef.current?.focus();
      }}
      destroyOnHidden
      footer={null}
      styles={{
        body: {
          height: '70vh',
          padding: 0,
          display: 'flex',
          flexDirection: 'column',
          overflow: 'hidden'
        }
      }}
    >
      <ChatWindow envId={envId} agentId={agentId} composerRef={chatComposerRef} />
    </Modal>
  );
}
