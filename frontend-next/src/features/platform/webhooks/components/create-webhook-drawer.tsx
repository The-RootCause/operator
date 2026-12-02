'use client';

import { Icons } from '@/components/icons';
import { LoadingButton } from '@/components/ui/loading-button';
import { useAppForm } from '@/lib/form';
import { populateFormFromEntity } from '@/lib/form-populate';
import { getErrorMessage, getFieldError } from '@/lib/platform-api/errors';
import { useCreateWebhook, useUpdateWebhook } from '../api/mutations';
import { WEBHOOK_EVENT_TYPE_OPTIONS } from '../event-types';
import { createWebhookSchema, type CreateWebhookFormValues } from '../schemas/webhook';
import { Button, Checkbox, Input, Modal } from 'antd';
import { cn } from '@/lib/utils';
import { DIALOG_STYLES, ModalFooter, ModalTitle } from '@/features/platform/settings/components/modal-title';
import { useEffect, useState } from 'react';
import { toast } from 'sonner';
import { RoleGate } from '@/components/platform/role-gate';
import type { WebhookEventType, WebhookSubscription } from '@/types/platform';

const EMPTY_VALUES: CreateWebhookFormValues = { url: '', eventTypes: [] };

/** Event tiles: short labels + an icon per event. */
const EVENT_SHORT_LABEL: Record<WebhookEventType, string> = {
  'conversation.started': 'Conversation started',
  'conversation.ended': 'Conversation ended',
  'message.received': 'User message',
  'message.sent': 'Agent message',
  'tool.called': 'Tool called',
  'runtime.session.start': 'Session started',
  'runtime.session.end': 'Session ended',
  'conversation.handoff.requested': 'Handoff requested',
  'conversation.handoff.started': 'Human joined',
  'conversation.handoff.ended': 'Handoff ended'
};

const EVENT_ICON: Record<WebhookEventType, keyof typeof Icons> = {
  'conversation.started': 'play',
  'conversation.ended': 'circleDot',
  'message.received': 'user',
  'message.sent': 'agents',
  'tool.called': 'tools',
  'runtime.session.start': 'play',
  'runtime.session.end': 'circleDot',
  'conversation.handoff.requested': 'user',
  'conversation.handoff.started': 'user',
  'conversation.handoff.ended': 'circleDot'
};

function FieldErrors({ id, errors }: { id?: string; errors: unknown[] }) {
  if (!errors.length) return null;
  const msg = errors
    .map((e) => (typeof e === 'string' ? e : (e as { message?: string })?.message))
    .filter(Boolean)
    .join(' ');
  return msg ? (
    <div id={id} role='alert' className='text-danger-text text-xs'>
      {msg}
    </div>
  ) : null;
}

/**
 * The plaintext-secret reveal (a 480px success state), shared by "Add endpoint" (create
 * response) and "Rotate secret" (rotate response) — the only two places the API ever returns it.
 * "Done" stays disabled until the user confirms they saved it.
 */
function SecretRevealBody({ secret }: { secret: string }) {
  async function handleCopySecret() {
    try {
      await navigator.clipboard.writeText(secret);
      toast.success('Secret copied to clipboard');
    } catch {
      toast.error('Could not copy to clipboard');
    }
  }

  return (
    <div className='flex flex-col gap-3'>
      <div className='flex gap-2'>
        <Input
          readOnly
          value={secret}
          aria-label='Signing secret'
          className='bg-surface-subtle h-[42px] rounded-input font-mono text-meta'
          onFocus={(e) => e.target.select()}
        />
        <button
          type='button'
          onClick={handleCopySecret}
          className='bg-inverse text-inverse-foreground inline-flex h-[42px] shrink-0 items-center gap-1.5 rounded-input px-3 text-body font-medium'
        >
          <Icons.copy size={17} />
          Copy
        </button>
      </div>
      <div className='bg-warning-soft text-warning-text flex gap-2.5 rounded-input px-3 py-2.5 text-meta leading-normal'>
        <Icons.warning size={18} className='text-warning shrink-0' />
        <div className='flex-1'>
          Store it in your secrets manager. Use it to verify the{' '}
          <span className='font-mono'>X-Webhook-Signature</span> header on every request.
        </div>
      </div>
    </div>
  );
}

function SecretRevealFooter({ onDone }: { onDone: () => void }) {
  const [savedAck, setSavedAck] = useState(false);
  return (
    <div className='flex items-center gap-2.5'>
      <div className='flex flex-1'>
        <Checkbox checked={savedAck} onChange={(e) => setSavedAck(e.target.checked)} className='text-ink text-body'>
          I&apos;ve saved the secret
        </Checkbox>
      </div>
      <Button type='primary' className='rounded-button' disabled={!savedAck} onClick={onDone}>
        Done
      </Button>
    </div>
  );
}

/** Standalone reveal modal for a rotated secret (see `webhooks-table.tsx`'s Rotate action). */
export function WebhookSecretRevealModal({ secret, onClose }: { secret: string | null; onClose: () => void }) {
  return (
    <Modal
      styles={DIALOG_STYLES}
      title={
        <ModalTitle
          tone='success'
          icon={<Icons.circleCheck size={22} />}
          title='Secret rotated'
          description="The old secret no longer verifies. Copy the new one now — it won't be shown again."
        />
      }
      width={480}
      open={secret !== null}
      closable={false}
      maskClosable={false}
      destroyOnHidden
      footer={<SecretRevealFooter onDone={onClose} />}
    >
      {secret && <SecretRevealBody secret={secret} />}
    </Modal>
  );
}

/**
 * Add/edit webhook endpoint `Modal` (520px form with event tiles), following `../../api-keys/components/
 * create-api-key-drawer.tsx`'s structure. Create mode diverges from that pattern after success:
 * instead of toasting and closing, the modal body switches into the secret reveal panel —
 * `POST .../webhooks` is the only endpoint (besides rotate) that ever returns it. Edit mode
 * (`editing` set) prefills URL + events and saves through `PUT .../webhooks/{id}`, keeping the
 * endpoint's enabled flag as is (URL and events used to be uneditable).
 *
 * Server-side validation errors (`WebhookUrlPolicy`: invalid URL, private/metadata target) come
 * back as `{field: "url", message}` and are shown under the URL field, not as a generic toast. The
 * URL input is a plain text input (`inputMode='url'`, `noValidate` form), not `type='url'`: the
 * browser's own constraint validation used to block submit silently for "not a url", so neither
 * the Zod message nor the server's ever appeared.
 *
 * `handleClose` (Cancel and the post-reveal "Done") resets `createdSecret` and the form
 * unconditionally, so a stale secret can never survive into the next open.
 */
function WebhookEndpointModal({
  envId,
  open,
  onOpenChange,
  editing = null
}: {
  envId: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  editing?: WebhookSubscription | null;
}) {
  const isEdit = editing !== null;
  const createWebhook = useCreateWebhook(envId);
  const updateWebhook = useUpdateWebhook(envId);
  const [createdSecret, setCreatedSecret] = useState<string | null>(null);

  const form = useAppForm({
    defaultValues: EMPTY_VALUES,
    validators: { onSubmit: createWebhookSchema },
    onSubmit: async ({ value }) => {
      const input = { url: value.url.trim(), eventTypes: value.eventTypes as WebhookEventType[] };
      try {
        if (editing) {
          await updateWebhook.mutateAsync({ id: editing.id, input: { ...input, enabled: editing.enabled } });
          toast.success('Endpoint updated');
          handleClose();
        } else {
          const result = await createWebhook.mutateAsync(input);
          toast.success('Webhook created');
          setCreatedSecret(result.secret);
        }
      } catch (error) {
        const fieldError = getFieldError(error);
        if (fieldError && (fieldError.field === 'url' || fieldError.field === 'eventTypes')) {
          form.setFieldMeta(fieldError.field, (meta) => ({
            ...meta,
            isTouched: true,
            errorMap: { ...meta?.errorMap, onSubmit: [{ message: fieldError.message }] }
          }));
          return;
        }
        toast.error(getErrorMessage(error, isEdit ? "Couldn't save the endpoint. Try again." : "Couldn't create webhook. Try again."));
      }
    }
  });

  useEffect(() => {
    if (!open) return;
    // `populateFormFromEntity`, not `form.reset(values)` — see `traffic-splits-view.tsx`'s note on
    // the stale-reactive-store issue with reset() for mounted fields.
    populateFormFromEntity(
      form,
      editing ? { url: editing.url, eventTypes: [...editing.eventTypes] } : EMPTY_VALUES
    );
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, editing]);

  function handleClose() {
    onOpenChange(false);
    setCreatedSecret(null);
    form.reset();
  }

  const isSaving = createWebhook.isPending || updateWebhook.isPending;
  const formId = isEdit ? 'edit-webhook-form' : 'create-webhook-drawer';

  return (
    <Modal
      styles={DIALOG_STYLES}
      title={
        createdSecret ? (
          <ModalTitle
            tone='success'
            icon={<Icons.circleCheck size={22} />}
            title='Endpoint added'
            description="Copy the signing secret now. It won't be shown again."
          />
        ) : (
          <ModalTitle
            icon={<Icons.webhook size={22} />}
            title={isEdit ? 'Edit webhook endpoint' : 'Add webhook endpoint'}
            description="We'll send a signed POST to this URL for each event you pick."
          />
        )
      }
      width={createdSecret ? 480 : 520}
      open={open}
      onCancel={handleClose}
      closable={!createdSecret}
      destroyOnHidden
      footer={
        createdSecret ? (
          <SecretRevealFooter onDone={handleClose} />
        ) : (
          <ModalFooter>
            <Button className='rounded-button' onClick={handleClose}>
              Cancel
            </Button>
            <LoadingButton loading={isSaving} type='submit' form={formId}>
              {isEdit ? 'Save changes' : 'Add endpoint'}
            </LoadingButton>
          </ModalFooter>
        )
      }
    >
      {createdSecret ? (
        <SecretRevealBody secret={createdSecret} />
      ) : (
        <form
          id={formId}
          noValidate
          className='flex flex-col gap-3.5'
          onSubmit={(e) => {
            e.preventDefault();
            form.handleSubmit();
          }}
        >
          <form.AppField
            name='url'
            children={(field) => {
              const invalid = field.state.meta.errors.length > 0;
              return (
                <div className='flex flex-col gap-1.5'>
                  <label htmlFor='webhook-url' className='text-ink text-body font-medium'>
                    Endpoint URL
                  </label>
                  <Input
                    id='webhook-url'
                    inputMode='url'
                    autoComplete='url'
                    spellCheck={false}
                    value={field.state.value}
                    onChange={(e) => field.handleChange(e.target.value)}
                    onBlur={field.handleBlur}
                    placeholder='https://example.com/webhooks/platform'
                    status={invalid ? 'error' : undefined}
                    aria-invalid={invalid}
                    aria-describedby={invalid ? 'webhook-url-error' : undefined}
                    className='h-10 rounded-input font-mono text-body'
                  />
                  <FieldErrors id='webhook-url-error' errors={field.state.meta.errors} />
                </div>
              );
            }}
          />
          <form.AppField
            name='eventTypes'
            mode='array'
            children={(field) => (
              <div className='flex flex-col gap-2'>
                <div className='text-ink text-body font-medium'>Events</div>
                <div className='grid grid-cols-2 gap-2 text-body'>
                  {WEBHOOK_EVENT_TYPE_OPTIONS.map((opt) => {
                    const checked = field.state.value.includes(opt.value);
                    const Icon = Icons[EVENT_ICON[opt.value]];
                    return (
                      <button
                        key={opt.value}
                        type='button'
                        role='checkbox'
                        aria-checked={checked}
                        onClick={() => {
                          if (checked) field.removeValue(field.state.value.indexOf(opt.value));
                          else field.pushValue(opt.value);
                        }}
                        className={cn(
                          'flex items-center gap-2 rounded-input px-2.5 py-2 text-left transition-colors',
                          checked
                            ? 'border-primary bg-primary-softer text-ink border-[1.5px]'
                            : 'border-border-strong text-ink-2 hover:bg-hover-wash border'
                        )}
                      >
                        <Icon size={17} className={checked ? 'text-primary' : 'text-ink-4'} />
                        {EVENT_SHORT_LABEL[opt.value]}
                      </button>
                    );
                  })}
                </div>
                <FieldErrors errors={field.state.meta.errors} />
              </div>
            )}
          />
        </form>
      )}
    </Modal>
  );
}

export function CreateWebhookDrawerTrigger({ envId }: { envId: string }) {
  const [open, setOpen] = useState(false);

  return (
    <>
      {/* ADMIN-only on the backend (infra/CLAUDE.md "Org authorization"): disabled with the reason for members. */}
      <RoleGate>
        <Button type='primary' className='rounded-button' icon={<Icons.add size={17} />} onClick={() => setOpen(true)}>
          Add endpoint
        </Button>
      </RoleGate>
      <WebhookEndpointModal envId={envId} open={open} onOpenChange={setOpen} />
    </>
  );
}

/** Controlled edit modal for one endpoint (opened from the endpoint card's actions menu). */
export function EditWebhookModal({
  envId,
  webhook,
  onClose
}: {
  envId: string;
  webhook: WebhookSubscription | null;
  onClose: () => void;
}) {
  return (
    <WebhookEndpointModal
      envId={envId}
      open={webhook !== null}
      onOpenChange={(next) => !next && onClose()}
      editing={webhook}
    />
  );
}
