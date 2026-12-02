'use client';

import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import { LoadingButton } from '@/components/ui/loading-button';
import { useAppForm } from '@/lib/form';
import { populateFormFromEntity } from '@/lib/form-populate';
import { useCreateEnvironmentVariable, useUpdateEnvironmentVariable } from '../api/mutations';
import { environmentVariableFormSchema, type EnvironmentVariableFormValues } from '../schemas/environment-variable';
import { useStore } from '@tanstack/react-form';
import { Button, Input, Modal, Select } from 'antd';
import * as React from 'react';
import { DIALOG_STYLES, ModalFooter, ModalTitle } from '@/features/platform/settings/components/modal-title';
import { toast } from 'sonner';
import { announceChange } from '../lib/announce-change';
import { VARIABLE_TYPE_OPTIONS, variableType, type EnvVar } from '../lib/variable-schema';
import { DeclarationHint } from './variable-badges';

const EMPTY_VALUES: EnvironmentVariableFormValues = { key: '', value: '', isSecret: false, type: 'string', description: '' };

function FieldErrors({ errors }: { errors: unknown[] }) {
  const msg = errors
    .map((e) => (typeof e === 'string' ? e : (e as { message?: string })?.message))
    .filter(Boolean)
    .join(' ');
  return msg ? <div className='text-danger text-xs'>{msg}</div> : null;
}

/**
 * Small (`width={480}`) create/edit `Modal`, following `../../api-keys/components/
 * create-api-key-drawer.tsx`'s exact pattern (open/onOpenChange local state, `destroyOnHidden`,
 * footer buttons). A single component handles both create and edit — `editing` selects which
 * mutation fires and locks the `key` field (only settable on create, like `tools/schemas/tool.ts`'s
 * `name`). A `Modal` rather than a side sheet, consistent with the rest of the app.
 */
function EnvironmentVariableDrawer({
  envId,
  envName,
  open,
  onOpenChange,
  editing
}: {
  envId: string;
  envName?: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  editing: EnvVar | null;
}) {
  const isCreate = editing === null;
  const createVariable = useCreateEnvironmentVariable(envId);
  const updateVariable = useUpdateEnvironmentVariable(envId, editing?.id ?? '');

  const form = useAppForm({
    defaultValues: EMPTY_VALUES,
    validators: { onSubmit: environmentVariableFormSchema },
    onSubmit: async ({ value }) => {
      const description = value.description.trim() === '' ? null : value.description.trim();
      if (isCreate) {
        await createVariable.mutateAsync(
          { key: value.key, value: value.value, isSecret: value.isSecret, type: value.type, description },
          {
            onSuccess: (result) => {
              announceChange(result, `Variable "${value.key}" created`);
              onOpenChange(false);
              form.reset();
            },
            onError: () => toast.error("Couldn't create variable. Try again.")
          }
        );
        return;
      }
      await updateVariable.mutateAsync(
        // On update an empty string clears the description (`null` would keep the current one).
        {
          key: editing?.key ?? value.key,
          // A secret's stored value is never returned: left blank, `null` keeps it.
          value: editing?.isSecret && value.isSecret && value.value === '' ? null : value.value,
          isSecret: value.isSecret,
          type: value.type,
          description: description ?? ''
        },
        {
          onSuccess: (result) => {
            announceChange(result, `Variable "${value.key}" updated`);
            onOpenChange(false);
          },
          onError: () => toast.error("Couldn't save variable. Try again.")
        }
      );
    }
  });

  React.useEffect(() => {
    if (!open) return;
    // Same stale-reactive-store bug as `tools/components/tool-editor/use-tool-editor-form.ts`'s `useEffect` (see
    // its header comment) — `form.reset(...)` doesn't propagate to the mounted `field.state.value`
    // subscriptions here, so every field stayed blank when editing an existing variable.
    // `populateFormFromEntity` sets each key through `setFieldValue` instead, which does.
    populateFormFromEntity(
      form,
      editing
        ? {
            key: editing.key,
            value: editing.value ?? '',
            isSecret: editing.isSecret,
            type: variableType(editing),
            description: editing.description ?? ''
          }
        : EMPTY_VALUES
    );
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, editing]);

  const isSecret = useStore(form.store, (s) => s.values.isSecret);
  const isSaving = createVariable.isPending || updateVariable.isPending;

  return (
    <Modal
      styles={DIALOG_STYLES}
      title={
        <ModalTitle
          icon={<Icons.braces size={22} />}
          title={isCreate ? 'Add variable' : `Edit vars.${editing?.key}`}
          description={envName ? <>Scoped to <span className='font-mono'>{envName}</span>.</> : 'Scoped to this environment.'}
        />
      }
      width={480}
      open={open}
      onCancel={() => onOpenChange(false)}
      destroyOnHidden
      footer={
        <ModalFooter>
          <Button className='rounded-button' onClick={() => onOpenChange(false)}>
            Cancel
          </Button>
          <LoadingButton className='rounded-button' loading={isSaving} type='submit' form='environment-variable-drawer'>
            {isCreate ? 'Add variable' : 'Save change'}
          </LoadingButton>
        </ModalFooter>
      }
    >
      <form
        id='environment-variable-drawer'
        className='flex flex-col'
        onSubmit={(e) => {
          e.preventDefault();
          form.handleSubmit();
        }}
      >
        <div className='flex flex-col gap-3.5'>
          <form.AppField
            name='key'
            children={(field) => (
              <div className='flex flex-col gap-1.5'>
                <label htmlFor='var-key' className='text-ink text-body font-medium'>
                  Key
                </label>
                <div
                  className={cn(
                    'border-border-strong focus-within:border-primary flex h-10 items-stretch overflow-hidden rounded-input border font-mono text-body',
                    !isCreate && 'bg-surface-subtle',
                    field.state.meta.errors.length > 0 && 'border-danger'
                  )}
                >
                  <span className='bg-surface-sunken text-ink-4 border-border-strong flex items-center border-r px-2.5'>
                    vars.
                  </span>
                  <input
                    id='var-key'
                    value={field.state.value}
                    disabled={!isCreate}
                    onChange={(e) => field.handleChange(e.target.value)}
                    onBlur={field.handleBlur}
                    placeholder='SUPPORT_EMAIL'
                    autoComplete='off'
                    className='text-ink placeholder:text-ink-6 min-w-0 flex-1 bg-transparent px-2.5 outline-none disabled:cursor-not-allowed'
                  />
                </div>
                <FieldErrors errors={field.state.meta.errors} />
              </div>
            )}
          />
          <form.AppField
            name='value'
            children={(field) => (
              <div className='flex flex-col gap-1.5'>
                <label htmlFor='var-value' className='text-ink text-body font-medium'>
                  Value
                </label>
                {isSecret ? (
                  <Input.Password
                    id='var-value'
                    value={field.state.value}
                    onChange={(e) => field.handleChange(e.target.value)}
                    onBlur={field.handleBlur}
                    autoComplete='new-password'
                    className='h-10 rounded-input text-sm'
                  />
                ) : (
                  <Input
                    id='var-value'
                    value={field.state.value}
                    onChange={(e) => field.handleChange(e.target.value)}
                    onBlur={field.handleBlur}
                    autoComplete='off'
                    className='h-10 rounded-input text-sm'
                  />
                )}
                <FieldErrors errors={field.state.meta.errors} />
              </div>
            )}
          />
          <div className='grid grid-cols-1 gap-3.5 sm:grid-cols-[140px_1fr]'>
            <form.AppField
              name='type'
              children={(field) => (
                <div className='flex flex-col gap-1.5'>
                  <label htmlFor='var-type' className='text-ink text-body font-medium'>
                    Type
                  </label>
                  <Select
                    id='var-type'
                    value={field.state.value}
                    onChange={(v) => field.handleChange(v)}
                    options={VARIABLE_TYPE_OPTIONS}
                    className='h-10 rounded-input'
                  />
                </div>
              )}
            />
            <form.AppField
              name='description'
              children={(field) => (
                <div className='flex flex-col gap-1.5'>
                  <label htmlFor='var-description' className='text-ink text-body font-medium'>
                    Description <span className='text-ink-5 font-normal'>(optional)</span>
                  </label>
                  <Input
                    id='var-description'
                    value={field.state.value}
                    onChange={(e) => field.handleChange(e.target.value)}
                    onBlur={field.handleBlur}
                    placeholder='What this value is for'
                    autoComplete='off'
                    className='h-10 rounded-input text-sm'
                  />
                  <FieldErrors errors={field.state.meta.errors} />
                </div>
              )}
            />
          </div>
          <form.AppField
            name='isSecret'
            children={(field) => (
              // The whole row is the switch's <label>: clicking "Secret" or its hint toggles it too.
              <label
                htmlFor='env-var-is-secret'
                className='border-border flex cursor-pointer items-center gap-2.5 rounded-input border px-3 py-2.5'
              >
                <Icons.lock size={19} className='text-ink-4 shrink-0' />
                <span className='flex min-w-0 flex-1 flex-col gap-0.5'>
                  <span id='env-var-is-secret-label' className='text-ink text-body font-medium'>
                    Secret
                  </span>
                  <span id='env-var-is-secret-hint' className='text-ink-4 text-xs'>
                    Hidden after saving and never shown again
                  </span>
                </span>
                <button
                  id='env-var-is-secret'
                  type='button'
                  role='switch'
                  aria-checked={field.state.value}
                  // Named/described by the visible text, not a duplicate aria-label.
                  aria-labelledby='env-var-is-secret-label'
                  aria-describedby='env-var-is-secret-hint'
                  onClick={() => field.handleChange(!field.state.value)}
                  className={cn(
                    'relative h-5 w-[34px] shrink-0 rounded-full transition-colors',
                    field.state.value ? 'bg-primary' : 'bg-border-strong'
                  )}
                >
                  <span
                    className={cn(
                      'bg-card absolute top-0.5 size-4 rounded-full shadow-xs transition-all',
                      field.state.value ? 'right-0.5' : 'left-0.5'
                    )}
                  />
                </button>
              </label>
            )}
          />
          <DeclarationHint />
        </div>
      </form>
    </Modal>
  );
}

export function useEnvironmentVariableDrawer({ envId, envName }: { envId: string; envName?: string }) {
  const [open, setOpen] = React.useState(false);
  const [editing, setEditing] = React.useState<EnvVar | null>(null);

  return {
    trigger: (
      <Button
        type='primary'
        className='rounded-button'
        icon={<Icons.add size={17} />}
        onClick={() => {
          setEditing(null);
          setOpen(true);
        }}
      >
        Add variable
      </Button>
    ),
    openCreate: () => {
      setEditing(null);
      setOpen(true);
    },
    openEdit: (variable: EnvVar) => {
      setEditing(variable);
      setOpen(true);
    },
    drawer: (
      <EnvironmentVariableDrawer envId={envId} envName={envName} open={open} onOpenChange={setOpen} editing={editing} />
    )
  };
}
