'use client';

import * as React from 'react';
import { useSuspenseQuery } from '@tanstack/react-query';
import { Button, Checkbox, Dropdown, Input, Modal, Switch, Tooltip } from 'antd';
import { toast } from 'sonner';
import { AlertModal } from '@/components/modal/alert-modal';
import { Icons } from '@/components/icons';
import { RoleGate } from '@/components/platform/role-gate';
import { DIALOG_STYLES, ModalFooter, ModalTitle } from '@/features/platform/settings/components/modal-title';
import { getErrorMessage, getFieldError } from '@/lib/platform-api/errors';
import { cn, formatExactTime, formatRelativeTime } from '@/lib/utils';
import {
  useCreateHandoffIntegration,
  useDeleteHandoffIntegration,
  useRotateHandoffSecret,
  useTestHandoffIntegration,
  useUpdateHandoffIntegration
} from '../api/mutations';
import { handoffIntegrationsQueryOptions } from '../api/queries';
import type { HandoffIntegration, HandoffTestResult } from '../api/types';

/**
 * Project → Integrations → Human handoff. CRUD over `GET/POST/PUT/DELETE
 * /api/v1/projects/{projectId}/handoff-integrations` (MEMBER reads, ADMIN writes), a "Test" round
 * trip (`POST …/{id}/test`: create + end a test conversation on the service), and the inbound
 * webhook details the service needs (URL + secret; the secret is shown once, on create/rotate).
 * At most one integration can be enabled per project — that's the one a handoff uses.
 */
export function HandoffIntegrationsView({ orgId, projectId }: { orgId: string; projectId: string }) {
  const { data: integrations } = useSuspenseQuery(handoffIntegrationsQueryOptions(projectId));
  const update = useUpdateHandoffIntegration(projectId);
  const remove = useDeleteHandoffIntegration(projectId);
  const rotate = useRotateHandoffSecret(projectId);
  const test = useTestHandoffIntegration(projectId);
  const [editing, setEditing] = React.useState<HandoffIntegration | 'new' | null>(null);
  const [deleteTarget, setDeleteTarget] = React.useState<HandoffIntegration | null>(null);
  const [rotateTarget, setRotateTarget] = React.useState<HandoffIntegration | null>(null);
  const [revealed, setRevealed] = React.useState<{ secret: string; rotated: boolean } | null>(null);
  const [testResults, setTestResults] = React.useState<Record<string, HandoffTestResult>>({});

  function toggleEnabled(i: HandoffIntegration) {
    update.mutate(
      { id: i.id, input: { enabled: !i.enabled } },
      {
        onSuccess: () => toast.success(i.enabled ? 'Integration disabled' : 'Integration enabled'),
        onError: (e) => toast.error(getErrorMessage(e, "Couldn't update the integration."))
      }
    );
  }

  function runTest(i: HandoffIntegration) {
    test.mutate(i.id, {
      onSuccess: (result) => {
        setTestResults((prev) => ({ ...prev, [i.id]: result }));
        if (result.ok) toast.success(`Handoff service reachable (${result.latencyMs} ms)`);
        else toast.error(result.error ?? 'Test failed');
      },
      onError: (e) => toast.error(getErrorMessage(e, "Couldn't run the test."))
    });
  }

  return (
    <div className='flex flex-col gap-5'>
      <div className='bg-card border-border flex flex-col gap-4 rounded-card border px-5 py-[18px]'>
        <div className='flex items-start gap-3'>
          <span className='bg-primary-soft text-primary inline-flex size-10 shrink-0 items-center justify-center rounded-tile'>
            <Icons.supportAgent size={22} />
          </span>
          <div className='flex min-w-0 flex-1 flex-col gap-1'>
            <div className='text-ink text-sm font-medium'>Human handoff (Voiceflow-compatible)</div>
            <div className='text-ink-3 text-body'>
              Hand a conversation to your own support desk. The platform calls your service&apos;s{' '}
              <span className='font-mono'>POST /conversations</span>, relays the user&apos;s messages and files to{' '}
              <span className='font-mono'>/conversations/{'{id}'}/messages</span>, and pauses the AI until your service
              sends <span className='font-mono'>conversation.ended</span>. Agents opt in with &quot;Allow human
              handoff&quot;; V4 clients use the <span className='font-mono'>live-agent-handoff</span> action.
            </div>
          </div>
          <RoleGate orgId={orgId}>
            <Button type='primary' icon={<Icons.add size={16} />} onClick={() => setEditing('new')}>
              Add integration
            </Button>
          </RoleGate>
        </div>
      </div>

      {integrations.length === 0 ? (
        <div className='border-border-strong flex flex-col items-center gap-2 rounded-card border border-dashed px-6 py-12 text-center'>
          <Icons.supportAgent size={22} className='text-ink-5' />
          <div className='text-ink text-sm font-medium'>No handoff service connected</div>
          <div className='text-ink-4 max-w-md text-body'>
            Add your service&apos;s base URL and token. You&apos;ll get a webhook URL and secret for sending agent
            events back.
          </div>
        </div>
      ) : (
        integrations.map((i) => {
          const result = testResults[i.id];
          return (
            <div key={i.id} className='bg-card border-border group flex flex-col gap-4 rounded-card border px-5 py-[18px]'>
              <div className='flex items-center gap-3'>
                <div className='flex min-w-0 flex-1 flex-col gap-1'>
                  <div className='flex items-center gap-2'>
                    <span className='text-ink truncate text-sm font-medium'>{i.name}</span>
                    <span className={cn('flex items-center gap-1.5 text-xs', i.enabled ? 'text-success' : 'text-ink-4')}>
                      <span className={cn('size-[7px] rounded-full', i.enabled ? 'bg-success' : 'bg-ink-6')} />
                      {i.enabled ? 'Enabled' : 'Disabled'}
                    </span>
                  </div>
                  <div className='text-ink-3 truncate font-mono text-meta' title={i.baseUrl}>
                    {i.baseUrl}
                  </div>
                </div>
                <RoleGate orgId={orgId}>
                  <Button loading={test.isPending && test.variables === i.id} icon={<Icons.science size={16} />} onClick={() => runTest(i)}>
                    Test
                  </Button>
                </RoleGate>
                <RoleGate orgId={orgId} mode='hide'>
                  <Dropdown
                    trigger={['click']}
                    menu={{
                      items: [
                        { key: 'edit', label: 'Edit', icon: <Icons.edit size={14} />, onClick: () => setEditing(i) },
                        {
                          key: 'toggle',
                          label: i.enabled ? 'Disable' : 'Enable',
                          icon: i.enabled ? <Icons.pause size={14} /> : <Icons.play size={14} />,
                          onClick: () => toggleEnabled(i)
                        },
                        {
                          key: 'delete',
                          label: 'Delete',
                          danger: true,
                          icon: <Icons.trash size={14} />,
                          onClick: () => setDeleteTarget(i)
                        }
                      ]
                    }}
                  >
                    <Button type='text' aria-label='Integration actions' icon={<Icons.dots size={18} />} />
                  </Dropdown>
                </RoleGate>
              </div>

              <div className='text-ink-3 flex flex-wrap gap-x-5 gap-y-1 text-meta'>
                <div>
                  Token <span className='text-ink'>{i.bearerTokenSet ? 'set' : 'none'}</span>
                </div>
                <div>
                  Default queue <span className='text-ink font-mono'>{i.defaultQueueId ?? '—'}</span>
                </div>
                <div>
                  Updated{' '}
                  <Tooltip title={formatExactTime(i.updatedAt)}>
                    <span className='text-ink'>{formatRelativeTime(i.updatedAt)}</span>
                  </Tooltip>
                </div>
              </div>

              {result && (
                <div
                  className={cn(
                    'flex gap-2 rounded-input px-3 py-2.5 text-meta leading-normal',
                    result.ok ? 'bg-success-soft text-success-text' : 'bg-danger-soft text-danger-text'
                  )}
                >
                  {result.ok ? <Icons.circleCheck size={18} className='shrink-0' /> : <Icons.warning size={18} className='shrink-0' />}
                  <div className='min-w-0 flex-1'>
                    {result.ok
                      ? `Created and closed test conversation ${result.conversationId} in ${result.latencyMs} ms${
                          result.message ? ` — “${result.message}”` : ''
                        }.`
                      : `Failed at ${result.step === 'create' ? 'POST /conversations' : 'POST /conversations/{id}/end'}${
                          result.status ? ` (HTTP ${result.status})` : ''
                        }: ${result.error}`}
                  </div>
                </div>
              )}

              <div className='border-surface-sunken flex flex-col gap-3 border-t pt-4'>
                <div className='text-ink text-sm font-medium'>Inbound webhook</div>
                <CopyField label='URL' value={i.webhookUrl} />
                <div className='flex items-center gap-2'>
                  <div className='border-border bg-surface-subtle text-ink-3 flex h-9 min-w-0 flex-1 items-center truncate rounded-button border px-2.5 font-mono text-meta'>
                    {i.inboundSecretPrefix}••••••••••••••••
                  </div>
                  <RoleGate orgId={orgId}>
                    <Button
                      className='rounded-button h-9'
                      loading={rotate.isPending && rotate.variables === i.id}
                      onClick={() => setRotateTarget(i)}
                    >
                      Rotate
                    </Button>
                  </RoleGate>
                </div>
                <div className='text-ink-4 text-xs leading-normal'>
                  Your service POSTs <span className='font-mono'>{'{projectId, events:[…]}'}</span> with{' '}
                  <span className='font-mono'>Authorization: Bearer &lt;secret&gt;</span>, or signs it Voiceflow-style (
                  <span className='font-mono'>X-Signature: primary=&lt;base64 HMAC-SHA256(secret, timestamp + body)&gt;</span>{' '}
                  + <span className='font-mono'>X-Signature-Timestamp</span>). Project id:{' '}
                  <span className='text-ink font-mono'>{projectId}</span>
                </div>
              </div>
            </div>
          );
        })
      )}

      <IntegrationModal
        key={editing === null ? 'closed' : editing === 'new' ? 'new' : editing.id}
        projectId={projectId}
        editing={editing}
        onClose={() => setEditing(null)}
        onCreated={(secret) => setRevealed({ secret, rotated: false })}
      />
      <SecretModal key={revealed?.secret ?? 'none'} revealed={revealed} onClose={() => setRevealed(null)} />
      <AlertModal
        isOpen={deleteTarget !== null}
        onClose={() => setDeleteTarget(null)}
        onConfirm={() =>
          deleteTarget &&
          remove.mutate(deleteTarget.id, {
            onSuccess: () => {
              toast.success('Integration deleted');
              setDeleteTarget(null);
            },
            onError: (e) => toast.error(getErrorMessage(e, "Couldn't delete the integration."))
          })
        }
        loading={remove.isPending}
        title='Delete handoff integration?'
        description='Handoffs can no longer start, and webhook calls with its secret are rejected. Past handoffs stay in the transcripts.'
        confirmLabel='Delete'
      />
      <AlertModal
        isOpen={rotateTarget !== null}
        onClose={() => setRotateTarget(null)}
        onConfirm={() =>
          rotateTarget &&
          rotate.mutate(rotateTarget.id, {
            onSuccess: (r) => {
              setRotateTarget(null);
              setRevealed({ secret: r.inboundSecret, rotated: true });
            },
            onError: (e) => toast.error(getErrorMessage(e, "Couldn't rotate the secret."))
          })
        }
        loading={rotate.isPending}
        title='Rotate inbound secret?'
        description='The current secret stops working immediately. Update your handoff service right after.'
        confirmLabel='Rotate'
      />
    </div>
  );
}

/** Read-only monospace field + Copy button (also reused by `runtime-api-keys`' one-time secret dialog). */
export function CopyField({ label, value }: { label: string; value: string }) {
  async function copy() {
    try {
      await navigator.clipboard.writeText(value);
      toast.success(`${label} copied`);
    } catch {
      toast.error('Could not copy to clipboard');
    }
  }
  return (
    <div className='flex items-center gap-2'>
      <Input readOnly value={value} aria-label={label} className='h-9 rounded-button font-mono text-meta' onFocus={(e) => e.target.select()} />
      <Button className='rounded-button h-9' icon={<Icons.copy size={16} />} onClick={copy}>
        Copy
      </Button>
    </div>
  );
}

function SecretModal({ revealed, onClose }: { revealed: { secret: string; rotated: boolean } | null; onClose: () => void }) {
  // Remounted per secret (`key`), so the acknowledgement starts unchecked each time.
  const [ack, setAck] = React.useState(false);
  return (
    <Modal
      styles={DIALOG_STYLES}
      title={
        <ModalTitle
          tone='success'
          icon={<Icons.circleCheck size={22} />}
          title={revealed?.rotated ? 'Secret rotated' : 'Integration added'}
          description="Copy the inbound webhook secret now — it won't be shown again."
        />
      }
      width={480}
      open={revealed !== null}
      closable={false}
      maskClosable={false}
      destroyOnHidden
      footer={
        <ModalFooter
          hint={
            <Checkbox checked={ack} onChange={(e) => setAck(e.target.checked)} className='text-ink text-body'>
              I&apos;ve saved the secret
            </Checkbox>
          }
        >
          <Button type='primary' className='rounded-button' disabled={!ack} onClick={onClose}>
            Done
          </Button>
        </ModalFooter>
      }
    >
      {revealed && (
        <div className='flex flex-col gap-3'>
          <CopyField label='Secret' value={revealed.secret} />
          <div className='bg-warning-soft text-warning-text flex gap-2.5 rounded-input px-3 py-2.5 text-meta leading-normal'>
            <Icons.warning size={18} className='text-warning shrink-0' />
            <div className='flex-1'>
              Your handoff service sends it as <span className='font-mono'>Authorization: Bearer &lt;secret&gt;</span> (or
              uses it as the HMAC key) on every call to the inbound webhook.
            </div>
          </div>
        </div>
      )}
    </Modal>
  );
}

interface FormState {
  name: string;
  baseUrl: string;
  bearerToken: string;
  defaultQueueId: string;
  enabled: boolean;
}

function IntegrationModal({
  projectId,
  editing,
  onClose,
  onCreated
}: {
  projectId: string;
  editing: HandoffIntegration | 'new' | null;
  onClose: () => void;
  onCreated: (secret: string) => void;
}) {
  const isEdit = editing !== null && editing !== 'new';
  const create = useCreateHandoffIntegration(projectId);
  const update = useUpdateHandoffIntegration(projectId);
  // Remounted per target (`key` in the parent), so the form starts from the edited integration;
  // the bearer token field always starts blank (it's write-only).
  const [form, setForm] = React.useState<FormState>(() =>
    editing && editing !== 'new'
      ? {
          name: editing.name,
          baseUrl: editing.baseUrl,
          bearerToken: '',
          defaultQueueId: editing.defaultQueueId ?? '',
          enabled: editing.enabled
        }
      : { name: '', baseUrl: '', bearerToken: '', defaultQueueId: '', enabled: true }
  );
  const [errors, setErrors] = React.useState<Partial<Record<keyof FormState, string>>>({});

  const set = (key: keyof FormState) => (e: React.ChangeEvent<HTMLInputElement>) =>
    setForm((prev) => ({ ...prev, [key]: e.target.value }));

  function onError(error: unknown) {
    const field = getFieldError(error);
    if (field && field.field in form) setErrors({ [field.field]: field.message });
    else toast.error(getErrorMessage(error, "Couldn't save the integration."));
  }

  function submit() {
    const next: Partial<Record<keyof FormState, string>> = {};
    if (!form.name.trim()) next.name = 'Enter a name.';
    if (!form.baseUrl.trim()) next.baseUrl = 'Enter the base URL.';
    setErrors(next);
    if (Object.keys(next).length) return;
    if (isEdit) {
      update.mutate(
        {
          id: (editing as HandoffIntegration).id,
          input: {
            name: form.name,
            baseUrl: form.baseUrl,
            defaultQueueId: form.defaultQueueId,
            enabled: form.enabled,
            ...(form.bearerToken ? { bearerToken: form.bearerToken } : {})
          }
        },
        {
          onSuccess: () => {
            toast.success('Integration saved');
            onClose();
          },
          onError
        }
      );
    } else {
      create.mutate(
        {
          name: form.name,
          baseUrl: form.baseUrl,
          bearerToken: form.bearerToken || undefined,
          defaultQueueId: form.defaultQueueId || undefined,
          enabled: form.enabled
        },
        {
          onSuccess: (r) => {
            onClose();
            onCreated(r.inboundSecret);
          },
          onError
        }
      );
    }
  }

  const field = (key: keyof FormState, label: string, input: React.ReactNode, hint?: string) => (
    <label className='flex flex-col gap-1.5'>
      <span className='text-ink text-body font-medium'>{label}</span>
      {input}
      {errors[key] ? (
        <span role='alert' className='text-danger-text text-xs'>
          {errors[key]}
        </span>
      ) : (
        hint && <span className='text-ink-4 text-xs'>{hint}</span>
      )}
    </label>
  );

  return (
    <Modal
      styles={DIALOG_STYLES}
      width={480}
      open={editing !== null}
      onCancel={onClose}
      destroyOnHidden
      title={
        <ModalTitle
          icon={<Icons.supportAgent size={22} />}
          title={isEdit ? 'Edit handoff integration' : 'Add handoff integration'}
          description='Your service implements Voiceflow’s custom handoff API.'
        />
      }
      footer={
        <ModalFooter>
          <Button onClick={onClose}>Cancel</Button>
          <Button type='primary' loading={create.isPending || update.isPending} onClick={submit}>
            {isEdit ? 'Save' : 'Add integration'}
          </Button>
        </ModalFooter>
      }
    >
      <form
        className='flex flex-col gap-4'
        noValidate
        onSubmit={(e) => {
          e.preventDefault();
          submit();
        }}
      >
        {field('name', 'Name', <Input value={form.name} onChange={set('name')} placeholder='Support desk' status={errors.name ? 'error' : undefined} />)}
        {field(
          'baseUrl',
          'Base URL',
          <Input
            value={form.baseUrl}
            onChange={set('baseUrl')}
            inputMode='url'
            placeholder='https://handoff.example.com/api'
            className='font-mono'
            status={errors.baseUrl ? 'error' : undefined}
          />,
          'We call {baseUrl}/conversations, …/messages and …/end. Private hosts need PLATFORM_HANDOFF_ALLOW_PRIVATE_TARGETS.'
        )}
        {field(
          'bearerToken',
          'Bearer token',
          <Input.Password
            value={form.bearerToken}
            onChange={set('bearerToken')}
            placeholder={isEdit && (editing as HandoffIntegration).bearerTokenSet ? 'Saved — leave blank to keep' : 'Optional'}
            autoComplete='off'
          />,
          'Sent as Authorization: Bearer <token>. Stored encrypted, never shown again.'
        )}
        {field('defaultQueueId', 'Default queue', <Input value={form.defaultQueueId} onChange={set('defaultQueueId')} placeholder='Optional, e.g. billing' />)}
        <div className='flex items-center justify-between gap-3'>
          <div className='flex flex-col'>
            <span className='text-ink text-body font-medium'>Enabled</span>
            <span className='text-ink-4 text-xs'>One enabled integration per project.</span>
          </div>
          <Switch checked={form.enabled} onChange={(enabled) => setForm((prev) => ({ ...prev, enabled }))} />
        </div>
        {errors.enabled && (
          <span role='alert' className='text-danger-text text-xs'>
            {errors.enabled}
          </span>
        )}
      </form>
    </Modal>
  );
}
