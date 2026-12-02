'use client';

import { useState } from 'react';
import dynamic from 'next/dynamic';
import { useQuery } from '@tanstack/react-query';
import { toast } from 'sonner';
import { Button, Skeleton, Switch, Typography } from 'antd';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import { useUpsertSubagent } from '../api/mutations';
import { environmentVariablesQueryOptions } from '@/features/platform/environment-variables/api/queries';
import { stateVariablesQueryOptions } from '@/features/platform/state-variables/api/queries';
import {
  buildVariableSuggestions,
  INPUT_TASK_SUGGESTION
} from '@/components/forms/fields/variable-autocomplete/variable-autocomplete';
import type { FormFieldLike } from '@/components/forms/fields/variable-autocomplete/variable-autocomplete-fields';

// `ssr: false` dynamic import — see agent-form.tsx's identical comment for the full root-cause
// writeup (CodeMirror 6 isn't SSR-safe; merely importing anything from this module, even just this
// one named export, pulls in its static `@codemirror/*` imports on the server too).
const VariableAutocompleteTextareaField = dynamic(
  () =>
    import('@/components/forms/fields/variable-autocomplete/variable-autocomplete-fields').then(
      (m) => m.VariableAutocompleteTextareaField
    ),
  { ssr: false, loading: () => <Skeleton active paragraph={{ rows: 3 }} /> }
);
import type { SubagentEdgeView } from '@/types/platform';

const { Text, Title } = Typography;

/** The subagent detail page's condition boxes are min-height 62 + 12px padding ×2 = 86px; the field reserves rows×20+16 px. */
const BARE_ROWS = 3.5;

/** The subagent detail page's condition boxes read as prose, not code: 13px sans at 1.55 line-height, 12px inset. */
const BARE_PROSE =
  '[&_.cm-content]:!font-sans [&_.cm-content]:!py-3 [&_.cm-content]:!leading-[1.55] [&_.cm-line]:!px-3 [&_.cm-editor]:!text-body';

/**
 * Nothing about this is page-specific (it operates on "whichever parent→child edge" via plain
 * `envId`/`agentId`/`edge` props), so it's shared: `subagent-detail-view.tsx` renders it with
 * `showFlags` omitted, and the compact right-rail
 * `agents/components/subagents-panel.tsx`'s "Customize" modal
 * (`subagent-conditions-modal.tsx`) renders it with `showFlags` for a lightweight in-panel override
 * path — same "share, don't reimplement" discipline `tool-access-section.tsx`'s
 * `ToolGrantDetailsModal` already established for tool grants.
 *
 * `showFlags`: the full `subagent-detail-view.tsx` page already has dedicated permission
 * `Switch` columns on `SubagentsView`'s table, so it never needs this editor to also expose them
 * (default `false`). The compact panel's modal has no other place to show them,
 * so it passes `showFlags` to get three inline `Switch` controls above the conditions grid, saved by
 * the same "Save conditions" click.
 */
export function ConditionsEditor({
  envId,
  agentId,
  edge,
  showFlags = false,
  bare = false,
  onSaved
}: {
  /** Omit the editor's own heading — the host (subagent detail page) supplies a card header. */
  bare?: boolean;
  envId: string;
  agentId: string;
  edge: SubagentEdgeView;
  /** Also show/allow editing the three permission flags (`canDelegate`/`canReadOutput`/`isVisible`) — the compact panel's modal has nowhere else to expose them. */
  showFlags?: boolean;
  /** Called after a successful save — the compact panel's modal uses this to close itself. */
  onSaved?: () => void;
}) {
  const upsertSubagent = useUpsertSubagent(envId, agentId);
  const [entryCondition, setEntryCondition] = useState(edge.entryCondition ?? '');
  const [exitCondition, setExitCondition] = useState(edge.exitCondition ?? '');
  const [canDelegate, setCanDelegate] = useState(edge.canDelegate);
  const [canReadOutput, setCanReadOutput] = useState(edge.canReadOutput);
  const [isVisible, setIsVisible] = useState(edge.isVisible);

  // `{{`-autocomplete for both fields — `state.`/`vars.` only (same namespace decision as the
  // agent-instructions field), plus `exitCondition` additionally gets the one hardcoded `input.task`
  // entry: the backend only exposes the parent's already-parsed delegation task at that specific
  // call site (`DelegatingSubagentTool.execute`), never a full schema-derived `input.*` set.
  const { data: environmentVariables } = useQuery(environmentVariablesQueryOptions(envId));
  const { data: stateVariables } = useQuery(stateVariablesQueryOptions(envId));
  const conditionSuggestions = buildVariableSuggestions([], environmentVariables, stateVariables);
  const exitConditionSuggestions = [...conditionSuggestions, INPUT_TASK_SUGGESTION];

  // `VariableAutocompleteTextareaField` expects a TanStack-Form-field-shaped object (`FormFieldLike`
  // — name/state/handleChange/handleBlur); this component is local-`useState`-driven, not backed by
  // a form, so a plain object standing in for that shape is enough (no library involved).
  const entryField: FormFieldLike = {
    name: 'entryCondition',
    state: { value: entryCondition, meta: { isTouched: false, errors: [] } },
    handleChange: setEntryCondition,
    handleBlur: () => {}
  };
  const exitField: FormFieldLike = {
    name: 'exitCondition',
    state: { value: exitCondition, meta: { isTouched: false, errors: [] } },
    handleChange: setExitCondition,
    handleBlur: () => {}
  };

  // Re-seed local state if the underlying edge data changes from elsewhere (e.g. a toggle flip's
  // optimistic update, or a refetch) — otherwise a stale local draft would silently win on save.
  // Compared and reset during render (React's own guidance for "adjusting state when a prop
  // changes") rather than via a useEffect, which would cause an extra render on every change.
  const [prevEdge, setPrevEdge] = useState(edge);
  if (
    edge.entryCondition !== prevEdge.entryCondition ||
    edge.exitCondition !== prevEdge.exitCondition ||
    edge.canDelegate !== prevEdge.canDelegate ||
    edge.canReadOutput !== prevEdge.canReadOutput ||
    edge.isVisible !== prevEdge.isVisible
  ) {
    setPrevEdge(edge);
    setEntryCondition(edge.entryCondition ?? '');
    setExitCondition(edge.exitCondition ?? '');
    setCanDelegate(edge.canDelegate);
    setCanReadOutput(edge.canReadOutput);
    setIsVisible(edge.isVisible);
  }

  const dirty =
    entryCondition !== (edge.entryCondition ?? '') ||
    exitCondition !== (edge.exitCondition ?? '') ||
    (showFlags &&
      (canDelegate !== edge.canDelegate ||
        canReadOutput !== edge.canReadOutput ||
        isVisible !== edge.isVisible));

  function handleSave() {
    upsertSubagent.mutate(
      {
        childAgentId: edge.childAgentId,
        canDelegate,
        canReadOutput,
        isVisible,
        entryCondition,
        exitCondition
      },
      {
        // Explicit confirmation either way — this save applies immediately (plain Postgres CRUD on
        // the edge row), so the user needs to know it landed (it used to be silent).
        onSuccess: () => {
          toast.success('Conditions saved');
          onSaved?.();
        },
        onError: () => toast.error("Couldn't save conditions. Try again.")
      }
    );
  }

  return (
    <div>
      {!bare && (
        <>
          <Title level={5} className='m-0 mb-1'>
            Delegation conditions
          </Title>
          <Text type='secondary' className='text-xs'>
            Natural-language guidance surfaced to the parent&apos;s model — not enforced, just
            context that shapes when it delegates and what it treats as &quot;done&quot;.
          </Text>
        </>
      )}

      {showFlags && (
        <div className='mt-3 flex flex-wrap gap-5'>
          <div className='flex items-center gap-1.5'>
            <Switch size='small' checked={canDelegate} onChange={setCanDelegate} />
            <Text className='text-xs'>Can delegate</Text>
          </div>
          <div className='flex items-center gap-1.5'>
            <Switch size='small' checked={canReadOutput} onChange={setCanReadOutput} />
            <Text className='text-xs'>Can read output</Text>
          </div>
          <div className='flex items-center gap-1.5'>
            <Switch size='small' checked={isVisible} onChange={setIsVisible} />
            <Text className='text-xs'>Visible</Text>
          </div>
        </div>
      )}

      <div className={cn('grid grid-cols-2 gap-4', !bare && 'mt-3 max-w-[720px]')}>
        <div className={cn('flex flex-col', bare ? 'gap-2' : 'gap-1')}>
          {bare ? (
            <div className='text-ink flex items-center gap-1.5 text-body font-medium'>
              <Icons.login size={17} className='text-success' />
              Hand off when
            </div>
          ) : (
            <>
              <Text strong className='text-xs'>
                Entry condition
              </Text>
              <div className='text-ink-4 text-xs'>
                When should the parent delegate to this subagent? Appended to the delegation tool&apos;s
                description.
              </div>
            </>
          )}
          <VariableAutocompleteTextareaField
            field={entryField}
            rows={bare ? BARE_ROWS : 3}
            className={bare ? BARE_PROSE : undefined}
            placeholder='e.g. "When the user asks about billing or invoices"'
            suggestions={conditionSuggestions}
          />
        </div>
        <div className={cn('flex flex-col', bare ? 'gap-2' : 'gap-1')}>
          {bare ? (
            <div className='text-ink flex items-center gap-1.5 text-body font-medium'>
              <Icons.logout size={17} className='text-destructive' />
              Done when
            </div>
          ) : (
            <>
              <Text strong className='text-xs'>
                Exit condition
              </Text>
              <div className='text-ink-4 text-xs'>
                When is this subagent&apos;s task done? Folded into the task text the subagent receives.
              </div>
            </>
          )}
          <VariableAutocompleteTextareaField
            field={exitField}
            rows={bare ? BARE_ROWS : 3}
            className={bare ? BARE_PROSE : undefined}
            placeholder='e.g. "Once the invoice has been located and its status reported"'
            suggestions={exitConditionSuggestions}
          />
        </div>
      </div>
      {/* Bare: the Save button only appears once a condition has been edited. */}
      {(!bare || dirty) && (
        <Button
          type='primary'
          size='small'
          className={bare ? 'mt-3' : 'mt-2'}
          disabled={!dirty}
          loading={upsertSubagent.isPending}
          onClick={handleSave}
        >
          Save conditions
        </Button>
      )}
    </div>
  );
}
