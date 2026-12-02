'use client';

import { Icons } from '@/components/icons';
import { FieldGroup } from '@/components/ui/field';
import { LoadingButton } from '@/components/ui/loading-button';
import { useAppForm } from '@/lib/form';
import { populateFormFromEntity } from '@/lib/form-populate';
import { useCreateStateVariable, useUpdateStateVariable } from '../api/mutations';
import {
  parseDefaultValue,
  stateVariableFormSchema,
  stringifyDefaultValue,
  STATE_VARIABLE_TYPES,
  type StateVariableFormValues
} from '../schemas/state-variable';
import { Button, Modal } from 'antd';
import * as React from 'react';
import { DIALOG_STYLES, ModalFooter, ModalTitle } from '@/features/platform/settings/components/modal-title';
import { toast } from 'sonner';
import { announceChange } from '@/features/platform/environment-variables/lib/announce-change';
import type { StateVariableSummary } from '@/types/platform';

const EMPTY_VALUES: StateVariableFormValues = { key: '', type: 'STRING', description: '', defaultValueText: '' };

const TYPE_OPTIONS = STATE_VARIABLE_TYPES.map((t) => ({ value: t, label: t }));

/**
 * Small (`width={480}`) create/edit `Modal` for the declared `{{state.*}}` registry
 * (`state_variable_declarations`) — follows `environment-variables/components/
 * environment-variable-drawer.tsx`'s exact pattern (single component for create+edit, `key` locked
 * after create, `useAppForm` + Zod). `defaultValueText` is a free-text JSON literal, parsed on
 * submit — see `schemas/state-variable.ts` for why a per-type input wasn't built instead. A `Modal`
 * rather than a side sheet, consistent with the rest of the app.
 */
function StateVariableDrawer({
  envId,
  open,
  onOpenChange,
  editing
}: {
  envId: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  editing: StateVariableSummary | null;
}) {
  const isCreate = editing === null;
  const createVariable = useCreateStateVariable(envId);
  const updateVariable = useUpdateStateVariable(envId, editing?.id ?? '');

  const form = useAppForm({
    defaultValues: EMPTY_VALUES,
    validators: { onSubmit: stateVariableFormSchema },
    onSubmit: async ({ value }) => {
      const input = {
        key: value.key,
        type: value.type,
        description: value.description.trim() === '' ? null : value.description,
        defaultValue: parseDefaultValue(value.defaultValueText)
      };
      if (isCreate) {
        await createVariable.mutateAsync(input, {
          onSuccess: (result) => {
            announceChange(result, `State variable "${value.key}" created`);
            onOpenChange(false);
            form.reset();
          },
          onError: () => toast.error("Couldn't create state variable. Try again.")
        });
        return;
      }
      await updateVariable.mutateAsync(input, {
        onSuccess: (result) => {
          announceChange(result, `State variable "${value.key}" updated`);
          onOpenChange(false);
        },
        onError: () => toast.error("Couldn't save state variable. Try again.")
      });
    }
  });

  React.useEffect(() => {
    if (!open) return;
    if (!editing) {
      populateFormFromEntity(form, EMPTY_VALUES);
      return;
    }
    // Same stale-reactive-store bug as `tools/components/tool-editor/use-tool-editor-form.ts`'s `useEffect` (see
    // its header comment) — `form.reset(...)` doesn't propagate to the mounted `field.state.value`
    // subscriptions here, so every field stayed blank when editing an existing state variable.
    // `populateFormFromEntity` sets each key through `setFieldValue` instead, which does.
    populateFormFromEntity(form, {
      key: editing.key,
      type: (editing.type as StateVariableFormValues['type']) ?? 'STRING',
      description: editing.description ?? '',
      defaultValueText: stringifyDefaultValue(editing.defaultValue)
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, editing]);

  const isSaving = createVariable.isPending || updateVariable.isPending;

  return (
    <Modal
      styles={DIALOG_STYLES}
      title={
        <ModalTitle
          icon={<Icons.database size={22} />}
          title={isCreate ? 'Add state variable' : `Edit state.${editing?.key}`}
          description='Declares a conversation-scoped state.* key for every new conversation in this environment.'
        />
      }
      width={480}
      open={open}
      onCancel={() => onOpenChange(false)}
      destroyOnHidden
      footer={
        <ModalFooter>
          <Button onClick={() => onOpenChange(false)}>Cancel</Button>
          <LoadingButton loading={isSaving} type='submit' form='state-variable-drawer'>
            {isCreate ? 'Add variable' : 'Save changes'}
          </LoadingButton>
        </ModalFooter>
      }
    >
      <form
        id='state-variable-drawer'
        className='space-y-6'
        onSubmit={(e) => {
          e.preventDefault();
          form.handleSubmit();
        }}
      >
        <FieldGroup>
          <form.AppField
            name='key'
            children={(field) => (
              <field.TextField
                label='Key'
                required
                disabled={!isCreate}
                placeholder='e.g. lastInvoiceId'
                description={
                  isCreate
                    ? 'Referenced from tools/agents as state.<key> — not editable afterward.'
                    : 'Not editable after creation.'
                }
              />
            )}
          />
          <form.AppField
            name='type'
            children={(field) => (
              <field.SelectField label='Type' required options={TYPE_OPTIONS} />
            )}
          />
          <form.AppField
            name='description'
            children={(field) => (
              <field.TextField label='Description' placeholder='What this state key holds (optional)' />
            )}
          />
          <form.AppField
            name='defaultValueText'
            children={(field) => (
              <field.TextField
                label='Default value'
                placeholder='e.g. "hello", 0, false, {"a":1}, [1,2] — JSON literal, optional'
                description="Seeded into every new conversation's state from turn one. Leave blank for no default."
              />
            )}
          />
        </FieldGroup>
      </form>
    </Modal>
  );
}

export function useStateVariableDrawer({ envId }: { envId: string }) {
  const [open, setOpen] = React.useState(false);
  const [editing, setEditing] = React.useState<StateVariableSummary | null>(null);

  return {
    trigger: (
      <Button
        type='primary'
        icon={<Icons.add size={16} />}
        onClick={() => {
          setEditing(null);
          setOpen(true);
        }}
      >
        Add state variable
      </Button>
    ),
    openEdit: (variable: StateVariableSummary) => {
      setEditing(variable);
      setOpen(true);
    },
    drawer: <StateVariableDrawer envId={envId} open={open} onOpenChange={setOpen} editing={editing} />
  };
}
