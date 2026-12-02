'use client';

/**
 * The editor's test panel — `POST …/functions/test` on the unsaved definition. Saving needs the
 * returned `testRunId` for this exact definition (test-first rule), so the editor owns the last
 * result (`TestState`) and this panel just reports it.
 */
import * as React from 'react';
import { useQuery } from '@tanstack/react-query';
import { Button, Select, Switch, Tooltip } from 'antd';
import { Icons } from '@/components/icons';
import { Callout } from '@/components/platform/ds';
import { PanelCard } from '@/features/platform/agents/components/list-primitives';
import { conversationsQueryOptions } from '@/features/platform/conversations/api/queries';
import { formatWhen, truncate } from '@/features/platform/conversations/lib/format';
import { getErrorMessage } from '@/lib/platform-api/errors';
import type { FunctionDefinition, FunctionRunDto, FunctionTriggerType } from '@/types/platform';
import { useTestFunction } from '../api/mutations';
import {
  buildRunParams,
  initialParamValues,
  TRIGGER_LABEL,
  TRIGGER_TYPES
} from '../lib/definition';
import { ParamsForm } from './params-form';
import { RunView } from './run-view';

export interface TestState {
  hash: string;
  run: FunctionRunDto;
}

/** A test counts for saving when it ran this exact definition and didn't fail. */
export function testPasses(test: TestState | null, hash: string): boolean {
  return (
    !!test &&
    test.hash === hash &&
    !!test.run.testRunId &&
    (test.run.status === 'SUCCEEDED' || test.run.status === 'SKIPPED')
  );
}

export function TranscriptSelect({
  envId,
  value,
  onChange,
  allowNone = true
}: {
  envId: string;
  value: string | null;
  onChange: (v: string | null) => void;
  allowNone?: boolean;
}) {
  const { data: conversations = [], isLoading } = useQuery(conversationsQueryOptions(envId));
  const options = React.useMemo(() => {
    const recent = conversations
      .toSorted((a, b) => (a.lastActivityAt < b.lastActivityAt ? 1 : -1))
      .slice(0, 200);
    const rows = recent.map((c) => {
      const preview = c.lastMessagePreview
        ? truncate(c.lastMessagePreview.replace(/\s+/g, ' '), 60)
        : 'No messages';
      const who = c.agentName ?? c.agentSlug ?? 'Agent';
      return {
        value: c.id,
        title: `${preview} ${who} ${c.id}`,
        label: (
          <span className='flex min-w-0 items-center gap-2'>
            <span className='text-ink min-w-0 flex-1 truncate'>{preview}</span>
            <span className='text-ink-4 shrink-0 text-caption'>
              {who} · {formatWhen(c.lastActivityAt)}
            </span>
          </span>
        )
      };
    });
    return allowNone
      ? [
          {
            value: '__none',
            title: 'No transcript',
            label: <span className='text-ink-3'>No transcript (transcript = null)</span>
          },
          ...rows
        ]
      : rows;
  }, [conversations, allowNone]);
  return (
    <Select
      value={value ?? (allowNone ? '__none' : undefined)}
      onChange={(v: string) => onChange(v === '__none' ? null : v)}
      options={options}
      loading={isLoading}
      showSearch
      optionFilterProp='title'
      placeholder='Search recent conversations'
      className='w-full'
    />
  );
}

export function TestPanel({
  envId,
  definition,
  hash,
  test,
  onTested,
  localIssueCount
}: {
  envId: string;
  definition: FunctionDefinition;
  hash: string;
  test: TestState | null;
  onTested: (t: TestState) => void;
  localIssueCount: number;
}) {
  const [transcriptId, setTranscriptId] = React.useState<string | null>(null);
  const [trigger, setTrigger] = React.useState<'manual' | FunctionTriggerType>('manual');
  const [sideEffects, setSideEffects] = React.useState(false);
  const [rawParams, setRawParams] = React.useState<Record<string, string>>(() =>
    initialParamValues(definition.params)
  );
  const [paramErrors, setParamErrors] = React.useState<Record<string, string>>({});
  const [error, setError] = React.useState<string | null>(null);
  const testMutation = useTestFunction(envId);

  // New params appear with their default; removed ones drop out.
  const paramKey = Object.keys(definition.params ?? {}).join('|');
  React.useEffect(() => {
    setRawParams((prev) => {
      const init = initialParamValues(definition.params);
      for (const k of Object.keys(init)) if (k in prev) init[k] = prev[k];
      return init;
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- keyed on the param names only
  }, [paramKey]);

  function run() {
    const { values, errors } = buildRunParams(definition.params, rawParams);
    setParamErrors(errors);
    if (Object.keys(errors).length) return;
    setError(null);
    const runHash = hash;
    testMutation.mutate(
      {
        definition,
        transcriptId: transcriptId ?? undefined,
        params: values,
        trigger,
        sideEffects
      },
      {
        onSuccess: (result) => onTested({ hash: runHash, run: result }),
        onError: (e) => setError(getErrorMessage(e, "Couldn't run the test."))
      }
    );
  }

  const stale = !!test && test.hash !== hash;
  const passes = testPasses(test, hash);

  return (
    <PanelCard
      title={
        <span className='flex items-center gap-2'>
          <Icons.flask size={17} className='text-primary' />
          Test
        </span>
      }
      action={
        passes ? (
          <span className='text-success-text inline-flex items-center gap-1 text-meta'>
            <Icons.circleCheck size={15} /> Ready to save
          </span>
        ) : undefined
      }
      bodyClassName='flex flex-col gap-4'
    >
      <div className='flex flex-col gap-1'>
        <span className='text-ink-2 text-meta font-medium'>Transcript</span>
        <TranscriptSelect envId={envId} value={transcriptId} onChange={setTranscriptId} />
      </div>
      <div className='flex flex-col gap-1'>
        <span className='text-ink-2 text-meta font-medium'>Trigger</span>
        <Select
          value={trigger}
          onChange={setTrigger}
          options={[
            { value: 'manual', label: 'Manual' },
            ...TRIGGER_TYPES.map((t) => ({ value: t, label: TRIGGER_LABEL[t] }))
          ]}
        />
      </div>
      {definition.params && Object.keys(definition.params).length > 0 && (
        <div className='flex flex-col gap-1.5'>
          <span className='text-ink-2 text-meta font-medium'>Params</span>
          <ParamsForm
            params={definition.params}
            values={rawParams}
            errors={paramErrors}
            onChange={setRawParams}
          />
        </div>
      )}
      <div className='flex items-start gap-2.5'>
        <Switch
          size='small'
          checked={sideEffects}
          onChange={setSideEffects}
          className='mt-0.5'
          aria-label='Side effects'
        />
        <span className='flex flex-col'>
          <span className='text-ink text-body'>Side effects</span>
          <span className='text-ink-4 text-caption'>
            {sideEffects
              ? 'set_state, webhook and call_tool run for real.'
              : 'Off: set_state, webhook and call_tool are dry (shown as DRY).'}
          </span>
        </span>
      </div>
      <Tooltip title={localIssueCount > 0 ? `${localIssueCount} issue(s) to fix first` : undefined}>
        <Button
          type='primary'
          icon={<Icons.play size={16} />}
          loading={testMutation.isPending}
          disabled={localIssueCount > 0}
          onClick={run}
          block
        >
          Run test
        </Button>
      </Tooltip>

      {error && <Callout tone='danger'>{error}</Callout>}
      {stale && !testMutation.isPending && (
        <Callout tone='warning' icon={<Icons.info size={16} />}>
          The definition changed since this test — run it again before saving.
        </Callout>
      )}
      {test && !testMutation.isPending && (
        <div className={stale ? 'opacity-60' : undefined}>
          <RunView run={test.run} compact />
        </div>
      )}
    </PanelCard>
  );
}
