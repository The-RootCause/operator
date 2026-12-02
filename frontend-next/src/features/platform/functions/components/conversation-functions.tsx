'use client';

/**
 * Functions on the conversation detail view:
 * - `ConversationFunctionsPanel` — the "Functions" tab: runs for this transcript
 *   (`GET /conversations/{id}/function-runs`, polling while one is RUNNING) + "Run function".
 * - `RunFunctionModal` — pick a function, fill its params, `POST …/functions/{id}/runs` with
 *   `wait: true`, show the result.
 * - `EndConversationButton` — `POST /conversations/{id}/end` (fires `transcript.ended`, so lifecycle
 *   functions start; the runs list watches for them for a short while afterwards).
 */
import * as React from 'react';
import Link from 'next/link';
import { useQuery } from '@tanstack/react-query';
import { Button, Modal, Select, Skeleton } from 'antd';
import { toast } from 'sonner';
import { Icons } from '@/components/icons';
import { Callout } from '@/components/platform/ds';
import { getErrorMessage, mutationErrorMessage } from '@/lib/platform-api/errors';
import type { FunctionRunDto } from '@/types/platform';
import { useEndConversation, useRunFunction } from '../api/mutations';
import {
  conversationFunctionRunsQueryOptions,
  functionQueryOptions,
  functionsQueryOptions
} from '../api/queries';
import { buildRunParams, initialParamValues } from '../lib/definition';
import { RunsGrid } from './function-runs-panel';
import { ParamsForm } from './params-form';
import { RunDetailModal, RunView } from './run-view';

const ENDED_STATUSES = new Set(['ENDED']);
export function isConversationEnded(status: string | null | undefined): boolean {
  return !!status && ENDED_STATUSES.has(status.toUpperCase());
}

export function ConversationFunctionsPanel({
  envId,
  conversationId,
  functionsHref,
  watchUntil = 0
}: {
  envId: string;
  conversationId: string;
  /** `…/env/{envId}/functions` */
  functionsHref: string;
  /** Poll until this timestamp even with nothing RUNNING (just after "End conversation"). */
  watchUntil?: number;
}) {
  const base = conversationFunctionRunsQueryOptions(conversationId);
  const runsQuery = useQuery({
    ...base,
    refetchInterval: (q) =>
      q.state.data?.some((r) => r.status === 'RUNNING') || Date.now() < watchUntil ? 2000 : false
  });
  const [openRun, setOpenRun] = React.useState<string | null>(null);
  const [runModalOpen, setRunModalOpen] = React.useState(false);
  const runs = runsQuery.data ?? [];
  const openSummary = runs.find((r) => r.id === openRun);

  return (
    <div className='flex min-w-0 flex-col gap-4 p-4 md:p-8'>
      <div className='flex flex-wrap items-center gap-3'>
        <div className='flex min-w-0 flex-1 flex-col gap-0.5'>
          <h2 className='text-ink text-title font-semibold'>Function runs</h2>
          <p className='text-ink-3 text-meta'>
            Lifecycle and manual runs of this environment’s functions on this transcript.
          </p>
        </div>
        <Button
          type='primary'
          icon={<Icons.play size={16} />}
          onClick={() => setRunModalOpen(true)}
        >
          Run function
        </Button>
      </div>
      {runsQuery.isLoading ? (
        <Skeleton active paragraph={{ rows: 4 }} />
      ) : runsQuery.error ? (
        <Callout tone='danger'>
          {getErrorMessage(runsQuery.error, "Couldn't load function runs.")}
        </Callout>
      ) : (
        <RunsGrid
          runs={runs}
          onOpen={setOpenRun}
          showFunction
          empty={
            <div className='text-ink-4 flex flex-col items-center gap-1 px-5 py-10 text-body'>
              <span className='text-ink font-medium'>No function runs on this transcript</span>
              <span>
                Functions with a lifecycle trigger run when it ends.{' '}
                <Link href={functionsHref} className='text-primary hover:underline'>
                  Manage functions
                </Link>
              </span>
            </div>
          }
        />
      )}
      <RunDetailModal
        runId={openRun}
        onClose={() => setOpenRun(null)}
        title={openSummary ? `Run of ${openSummary.functionSlug}` : undefined}
        footer={
          openSummary?.functionId ? (
            <Link
              href={`${functionsHref}/${openSummary.functionId}?tab=runs&run=${openSummary.id}`}
              className='text-primary text-body hover:underline'
            >
              Open in function
            </Link>
          ) : null
        }
      />
      <RunFunctionModal
        envId={envId}
        conversationId={conversationId}
        open={runModalOpen}
        onClose={() => setRunModalOpen(false)}
      />
    </div>
  );
}

export function RunFunctionModal({
  envId,
  conversationId,
  open,
  onClose
}: {
  envId: string;
  conversationId: string;
  open: boolean;
  onClose: () => void;
}) {
  const { data: functions = [], isLoading } = useQuery({
    ...functionsQueryOptions(envId),
    enabled: open
  });
  const [functionId, setFunctionId] = React.useState<string | null>(null);
  const fnQuery = useQuery({
    ...functionQueryOptions(envId, functionId ?? ''),
    enabled: open && !!functionId
  });
  const params = fnQuery.data?.definition.params;
  const [raw, setRaw] = React.useState<Record<string, string>>({});
  const [errors, setErrors] = React.useState<Record<string, string>>({});
  const [result, setResult] = React.useState<FunctionRunDto | null>(null);
  const runMutation = useRunFunction(envId);

  // A different function (or a reload of it) resets the params form — adjusted during render.
  const [paramsFor, setParamsFor] = React.useState<typeof params | null>(null);
  if (params !== paramsFor) {
    setParamsFor(params);
    setRaw(initialParamValues(params));
    setErrors({});
    setResult(null);
  }

  function close() {
    onClose();
    setResult(null);
  }

  function run() {
    if (!functionId) return;
    const { values, errors: errs } = buildRunParams(params, raw);
    setErrors(errs);
    if (Object.keys(errs).length) return;
    setResult(null);
    runMutation.mutate(
      { functionId, request: { transcriptId: conversationId, params: values, wait: true } },
      {
        onSuccess: setResult,
        onError: (e) =>
          toast.error(getErrorMessage(e, mutationErrorMessage(e, "Couldn't run the function.")))
      }
    );
  }

  return (
    <Modal
      open={open}
      onCancel={close}
      title='Run function on this transcript'
      width={600}
      destroyOnHidden
      styles={{ body: { maxHeight: '70vh', overflowY: 'auto' } }}
      footer={
        <div className='flex justify-end gap-2'>
          <Button onClick={close}>Close</Button>
          <Button
            type='primary'
            icon={<Icons.play size={16} />}
            disabled={!functionId || fnQuery.isLoading}
            loading={runMutation.isPending}
            onClick={run}
          >
            {result ? 'Run again' : 'Run'}
          </Button>
        </div>
      }
    >
      <div className='flex flex-col gap-4 pt-1'>
        <div className='flex flex-col gap-1'>
          <span className='text-ink-2 text-meta font-medium'>Function</span>
          <Select
            value={functionId ?? undefined}
            onChange={setFunctionId}
            loading={isLoading}
            showSearch
            optionFilterProp='title'
            placeholder={
              functions.length === 0 && !isLoading
                ? 'No functions in this environment'
                : 'Pick a function'
            }
            options={functions.map((f) => ({
              value: f.id,
              title: `${f.name ?? ''} ${f.slug}`,
              label: (
                <span className='flex items-center gap-2'>
                  <span className='text-ink truncate'>{f.name || f.slug}</span>
                  {f.name && <span className='text-ink-4 font-mono text-caption'>{f.slug}</span>}
                </span>
              )
            }))}
          />
        </div>
        {functionId &&
          (fnQuery.isLoading ? (
            <Skeleton active paragraph={{ rows: 2 }} />
          ) : fnQuery.error ? (
            <Callout tone='danger'>
              {getErrorMessage(fnQuery.error, "Couldn't load the function.")}
            </Callout>
          ) : (
            <div className='flex flex-col gap-1.5'>
              <span className='text-ink-2 text-meta font-medium'>Params</span>
              <ParamsForm params={params} values={raw} errors={errors} onChange={setRaw} />
            </div>
          ))}
        <p className='text-ink-4 text-caption'>
          Runs for real (state updates, webhooks and tool calls happen) and waits up to 60 s.
        </p>
        {runMutation.isPending && <Skeleton active paragraph={{ rows: 3 }} />}
        {result && !runMutation.isPending && (
          <div className='border-border border-t pt-4'>
            {result.status === 'RUNNING' && (
              <Callout tone='primary' className='mb-3'>
                Still running after 60 s — it will show up in the runs list when it finishes.
              </Callout>
            )}
            <RunView run={result} compact />
          </div>
        )}
      </div>
    </Modal>
  );
}

export function EndConversationButton({
  conversationId,
  onEnded
}: {
  conversationId: string;
  onEnded?: () => void;
}) {
  const end = useEndConversation(conversationId);
  const [confirmOpen, setConfirmOpen] = React.useState(false);
  return (
    <>
      <button
        type='button'
        onClick={() => setConfirmOpen(true)}
        className='border-border-strong text-ink hover:bg-surface-subtle flex h-8 shrink-0 items-center gap-1.5 rounded-button border px-3 text-meta font-medium whitespace-nowrap'
      >
        <Icons.stopCircle size={16} />
        End conversation
      </button>
      <Modal
        open={confirmOpen}
        title='End this conversation?'
        onCancel={() => setConfirmOpen(false)}
        width={480}
        okText='End conversation'
        okButtonProps={{ danger: true, loading: end.isPending }}
        onOk={() =>
          end.mutate(undefined, {
            onSuccess: () => {
              setConfirmOpen(false);
              toast.success('Conversation ended — lifecycle functions are starting');
              onEnded?.();
            },
            onError: (e) =>
              toast.error(
                getErrorMessage(e, mutationErrorMessage(e, "Couldn't end the conversation."))
              )
          })
        }
      >
        <p className='text-ink-3 text-body'>
          The transcript is closed and functions triggered on{' '}
          <span className='font-mono'>transcript.ended</span> run in the background.
        </p>
      </Modal>
    </>
  );
}
