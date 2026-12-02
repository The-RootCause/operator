'use client';

import { Icons } from '@/components/icons';
import { Button as ShadcnButton } from '@/components/ui/button';
import { Switch as ShadcnSwitch } from '@/components/ui/switch';
import { DataTable } from '@/components/platform/data-table/data-table';
import { DataTableColumnHeader } from '@/components/platform/data-table/data-table-column-header';
import {
  DataTableCellBar,
  DataTableCellCode
} from '@/components/platform/data-table/data-table-cell';
import { useDataTable } from '@/components/platform/data-table/use-data-table';
import { FieldGroup } from '@/components/ui/field';
import { useAppForm } from '@/lib/form';
import { populateFormFromEntity } from '@/lib/form-populate';
import { getErrorMessage, getFieldError } from '@/lib/platform-api/errors';
import { environmentsQueryOptions } from '@/features/platform/environments/api/queries';
import {
  useCreateTrafficSplit,
  useDeleteTrafficSplit,
  useUpdateTrafficSplit
} from '../api/mutations';
import { trafficSplitsQueryOptions } from '../api/queries';
import { trafficSplitFormSchema, type TrafficSplitFormValues } from '../schemas/traffic-split';
import { useQuery, useSuspenseQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { Button, Modal, Popconfirm } from 'antd';
import * as React from 'react';
import { toast } from 'sonner';
import type { Environment, TrafficSplitSummary } from '@/types/platform';

/** Enabled splits of one source can never total more than this (enforced server-side too). */
const MAX_TOTAL = 100;

const EMPTY_VALUES: TrafficSplitFormValues = {
  targetEnvironmentId: '',
  percentage: 10,
  enabled: true
};

/**
 * Percentage-based traffic-split rules for one environment — route a slice of this environment's
 * conversations to a different environment, consistently by user id (a deterministic hash,
 * verified server-side by a passing backend unit test). `envId` is always the SOURCE environment
 * here, matching `../../merge/api/service.ts`'s `envId`-is-always-source convention — there's no
 * `sourceEnvironmentId` in any request body, it's implied by the path.
 *
 * Split into a `useTrafficSplitsView` hook (owns the create/edit `Modal` state, returns a `trigger`
 * button + `drawer`) and this `TrafficSplitsTable` (the suspending list) — same
 * shared-state-between-a-header-trigger-and-a-list-body shape as
 * `../../environment-variables/components/environment-variable-drawer.tsx`'s
 * `useEnvironmentVariableDrawer`. Actions like "New rule" belong in the card's header; if this
 * component owned both the trigger AND the table in one suspending component, the button would
 * have to render inside its own body, below the table — the parent Card's `title` has no way to reach a button
 * that only exists once this component's data has loaded. Splitting the trigger out into its own non-suspending hook lets the
 * parent (`../../environments/components/environment-overview-view.tsx`) render it in the Card's
 * `extra` slot immediately, independent of the table's own loading state.
 *
 * Mounted below the Agents/Tools row on `../../environments/components/environment-overview-view.tsx`.
 */
export function useTrafficSplitsView({ projectId, envId }: { projectId: string; envId: string }) {
  // `useQuery`, not `useSuspenseQuery` — this hook is called directly in the parent's render, NOT
  // inside `TrafficSplitsTable`'s own `<Suspense>` boundary, so a suspending call here would widen
  // that boundary to the whole page instead of just the table. Shares the exact same query cache
  // entry as `TrafficSplitsTable`'s own `useSuspenseQuery(environmentsQueryOptions(projectId))`
  // below (same query key) — this is a cache read, not a second network request in practice.
  const { data: environments } = useQuery(environmentsQueryOptions(projectId));
  const otherEnvironments = React.useMemo(
    () => (environments ?? []).filter((e) => e.id !== envId),
    [environments, envId]
  );
  // One rule per (source, target) — enforced server-side (409 on `targetEnvironmentId`). Same
  // cache entry as the table's own suspending query.
  const { data: splits } = useQuery(trafficSplitsQueryOptions(envId));
  const unsplitCount = otherEnvironments.filter((e) => !(splits ?? []).some((s) => s.targetEnvironmentId === e.id)).length;

  const [drawerOpen, setDrawerOpen] = React.useState(false);
  const [editing, setEditing] = React.useState<TrafficSplitSummary | null>(null);

  return {
    trigger: (
      <Button
        size='small'
        icon={<Icons.add size={14} />}
        onClick={() => {
          setEditing(null);
          setDrawerOpen(true);
        }}
        disabled={unsplitCount === 0}
        title={otherEnvironments.length > 0 && unsplitCount === 0 ? 'Every other environment already has a rule. Edit one instead.' : undefined}
      >
        Add split
      </Button>
    ),
    openEdit: (split: TrafficSplitSummary) => {
      setEditing(split);
      setDrawerOpen(true);
    },
    drawer: (
      <TrafficSplitModal
        envId={envId}
        open={drawerOpen}
        onOpenChange={setDrawerOpen}
        editing={editing}
        otherEnvironments={otherEnvironments}
      />
    )
  };
}

export function TrafficSplitsTable({
  projectId,
  envId,
  onEdit
}: {
  projectId: string;
  envId: string;
  onEdit: (split: TrafficSplitSummary) => void;
}) {
  const { data: splits } = useSuspenseQuery(trafficSplitsQueryOptions(envId));
  const { data: environments } = useSuspenseQuery(environmentsQueryOptions(projectId));

  const updateSplit = useUpdateTrafficSplit(envId);
  const deleteSplit = useDeleteTrafficSplit(envId);

  function envLabel(id: string) {
    const env = environments.find((e) => e.id === id);
    return env ? `${env.name} (${env.branchName})` : id;
  }

  function handleToggleEnabled(split: TrafficSplitSummary, enabled: boolean) {
    updateSplit.mutate(
      {
        splitId: split.id,
        input: {
          targetEnvironmentId: split.targetEnvironmentId,
          percentage: split.percentage,
          enabled
        }
      },
      // e.g. re-enabling a rule that would push the total past 100% — show the server's reason.
      { onError: (error) => toast.error(getErrorMessage(error, "Couldn't update the rule. Try again.")) }
    );
  }

  function handleDelete(split: TrafficSplitSummary) {
    deleteSplit.mutate(split.id, {
      onSuccess: () => toast.success('Rule deleted'),
      onError: (error) => toast.error(getErrorMessage(error, "Couldn't delete the rule. Try again."))
    });
  }

  const columns = React.useMemo<ColumnDef<TrafficSplitSummary>[]>(
    () => [
      {
        id: 'target',
        accessorFn: (row) => envLabel(row.targetEnvironmentId),
        header: ({ column }) => <DataTableColumnHeader column={column} title='Target environment' />,
        cell: ({ getValue }) => <DataTableCellCode value={getValue<string>()} />
      },
      {
        accessorKey: 'percentage',
        header: ({ column }) => <DataTableColumnHeader column={column} title='Percentage' />,
        cell: ({ getValue }) => (
          <div className='max-w-50'>
            <DataTableCellBar value={getValue<number>()} min={0} max={100} unit='%' />
          </div>
        )
      },
      {
        accessorKey: 'enabled',
        header: ({ column }) => <DataTableColumnHeader column={column} title='Enabled' />,
        cell: ({ row }) => (
          <ShadcnSwitch
            checked={row.original.enabled}
            disabled={updateSplit.isPending && updateSplit.variables?.splitId === row.original.id}
            onClick={(e) => e.stopPropagation()}
            onCheckedChange={(checked) => handleToggleEnabled(row.original, checked)}
          />
        )
      },
      {
        id: 'actions',
        header: '',
        enableSorting: false,
        enableHiding: false,
        cell: ({ row }) => (
          // Row itself is clickable to edit (see onRowClick below) — delete stays the one explicit,
          // clearly-distinct secondary action (destructive, so it shouldn't be the row-click target).
          // React synthetic events follow component ownership, not DOM placement, so EVERY click
          // inside Popconfirm's portaled overlay (OK, Cancel, the panel itself) bubbles up to the
          // row's onClick. Stopping only OK's event (as before) let Cancel open the Edit modal;
          // this presentation-only wrapper stops all of them in one place.
          <div
            className='flex justify-end'
            role='presentation'
            onClick={(e) => e.stopPropagation()}
            onKeyDown={(e) => e.stopPropagation()}
          >
            <Popconfirm
              title='Delete this rule?'
              description='Conversations will stop being routed to this target.'
              okText='Delete'
              okButtonProps={{ danger: true }}
              // The trash button is the table's right-most cell: anchor the panel's right edge to
              // it so it opens leftwards instead of being clipped by the viewport.
              placement='topRight'
              onConfirm={() => handleDelete(row.original)}
            >
              <ShadcnButton
                variant='ghost'
                size='icon'
                className='size-8 text-destructive hover:text-destructive'
                aria-label='Delete rule'
                disabled={deleteSplit.isPending && deleteSplit.variables === row.original.id}
              >
                <Icons.trash className='size-3.5' />
              </ShadcnButton>
            </Popconfirm>
          </div>
        )
      }
    ],
    [envLabel, handleToggleEnabled, handleDelete, updateSplit.isPending, updateSplit.variables, deleteSplit.isPending, deleteSplit.variables]
  );

  const { table } = useDataTable({
    data: splits,
    columns,
    columnIds: ['target', 'percentage', 'enabled']
  });

  return (
    <DataTable
      table={table}
      onRowClick={onEdit}
      emptyState={{
        title: 'No traffic-split rules yet',
        description: 'Route a slice of this environment’s conversations to a different environment.'
      }}
    />
  );
}

/**
 * Small (`width={480}`) new/edit `Modal` for one traffic-split rule (target environment/percentage/
 * enabled — 3 fields). A `Modal` rather than a side sheet, consistent with the rest of the app.
 */
function TrafficSplitModal({
  envId,
  open,
  onOpenChange,
  editing,
  otherEnvironments
}: {
  envId: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  editing: TrafficSplitSummary | null;
  otherEnvironments: Environment[];
}) {
  const isCreate = editing === null;
  const createSplit = useCreateTrafficSplit(envId);
  const updateSplit = useUpdateTrafficSplit(envId);
  const { data: splits } = useQuery({ ...trafficSplitsQueryOptions(envId), enabled: open });

  // What the OTHER enabled rules on this source already route — the backend rejects any change
  // that pushes the enabled total past 100%, so say so up front instead of after a 400.
  const allocatedElsewhere = (splits ?? [])
    .filter((s) => s.enabled && s.id !== editing?.id)
    .reduce((sum, s) => sum + s.percentage, 0);
  const available = Math.max(0, MAX_TOTAL - allocatedElsewhere);
  // Targets another rule on this source already routes to can't get a second rule — they're
  // listed but disabled; the rule being edited keeps its own target selectable.
  const takenTargets = new Set((splits ?? []).filter((s) => s.id !== editing?.id).map((s) => s.targetEnvironmentId));

  function showFieldError(name: keyof TrafficSplitFormValues, message: string) {
    form.setFieldMeta(name, (meta) => ({
      ...meta,
      isTouched: true,
      errorMap: { ...meta?.errorMap, onSubmit: [{ message }] }
    }));
  }

  const form = useAppForm({
    defaultValues: EMPTY_VALUES,
    validators: { onSubmit: trafficSplitFormSchema },
    onSubmit: async ({ value }) => {
      if (value.enabled && value.percentage > available) {
        showFieldError(
          'percentage',
          `Enabled rules can't total more than 100%. ${allocatedElsewhere}% is already split, so at most ${available}% is available.`
        );
        return;
      }
      try {
        if (isCreate) {
          await createSplit.mutateAsync(value);
          toast.success('Rule created');
          onOpenChange(false);
          form.reset();
        } else {
          await updateSplit.mutateAsync({ splitId: editing.id, input: value });
          toast.success('Rule updated');
          onOpenChange(false);
        }
      } catch (error) {
        const fieldError = getFieldError(error);
        if (fieldError && fieldError.field in EMPTY_VALUES) {
          showFieldError(fieldError.field as keyof TrafficSplitFormValues, fieldError.message);
          return;
        }
        toast.error(getErrorMessage(error, isCreate ? "Couldn't create the rule. Try again." : "Couldn't save the rule. Try again."));
      }
    }
  });

  React.useEffect(() => {
    if (!open) return;
    // Same stale-reactive-store bug as `tools/components/tool-editor/use-tool-editor-form.ts`'s `useEffect` (see
    // its header comment) — `form.reset(...)` doesn't propagate to the mounted `field.state.value`
    // subscriptions here, so every field stayed blank when editing an existing rule.
    // `populateFormFromEntity` sets each key through `setFieldValue` instead, which does.
    populateFormFromEntity(
      form,
      editing
        ? {
            targetEnvironmentId: editing.targetEnvironmentId,
            percentage: editing.percentage,
            enabled: editing.enabled
          }
        : EMPTY_VALUES
    );
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, editing]);

  const isSaving = createSplit.isPending || updateSplit.isPending;

  return (
    <Modal
      title={isCreate ? 'New traffic-split rule' : 'Edit rule'}
      width={480}
      open={open}
      onCancel={() => onOpenChange(false)}
      destroyOnHidden
      footer={
        <div className='flex justify-end gap-2'>
          <Button onClick={() => onOpenChange(false)}>Cancel</Button>
          <Button type='primary' htmlType='submit' form='traffic-split-drawer' loading={isSaving}>
            {isCreate ? 'Create rule' : 'Save changes'}
          </Button>
        </div>
      }
    >
      <form
        id='traffic-split-drawer'
        className='space-y-6'
        onSubmit={(e) => {
          e.preventDefault();
          form.handleSubmit();
        }}
      >
        <FieldGroup>
          <form.AppField
            name='targetEnvironmentId'
            children={(field) => (
              <field.SelectField
                label='Target environment'
                required
                placeholder='Choose an environment…'
                description={
                  takenTargets.size > 0
                    ? 'One rule per target: environments that already have a rule from here are greyed out. Edit their rule instead.'
                    : undefined
                }
                options={otherEnvironments.map((env) => ({
                  value: env.id,
                  label: takenTargets.has(env.id)
                    ? `${env.name} (${env.branchName}) · already has a rule`
                    : `${env.name} (${env.branchName})`,
                  disabled: takenTargets.has(env.id)
                }))}
              />
            )}
          />
          <form.AppField
            name='percentage'
            children={(field) => (
              <field.SliderField
                label='Percentage of traffic'
                min={0}
                max={100}
                step={1}
                description={
                  allocatedElsewhere > 0
                    ? `Other enabled rules already route ${allocatedElsewhere}%. Up to ${available}% is available.`
                    : 'Enabled rules from this environment can total at most 100%.'
                }
              />
            )}
          />
          <form.AppField
            name='enabled'
            children={(field) => (
              <field.SwitchField
                label='Enabled'
                description='Turn this rule off without deleting it.'
              />
            )}
          />
        </FieldGroup>
      </form>
    </Modal>
  );
}
