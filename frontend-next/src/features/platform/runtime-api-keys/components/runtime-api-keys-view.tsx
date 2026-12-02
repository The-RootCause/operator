'use client';

import * as React from 'react';
import { useQuery } from '@tanstack/react-query';
import { Button, Checkbox, Dropdown, Input, Modal, Skeleton, Tooltip } from 'antd';
import { toast } from 'sonner';
import { AlertModal } from '@/components/modal/alert-modal';
import { Icons } from '@/components/icons';
import { useOrgRole } from '@/hooks/use-org-role';
import { CopyField } from '@/features/platform/handoff/components/handoff-integrations-view';
import { DIALOG_STYLES, ModalFooter, ModalTitle } from '@/features/platform/settings/components/modal-title';
import { getErrorMessage } from '@/lib/platform-api/errors';
import { cn, formatExactTime, formatRelativeTime } from '@/lib/utils';
import type { RuntimeApiKeySummary } from '@/types/platform';
import { useCreateRuntimeApiKey, useRevokeRuntimeApiKey } from '../api/mutations';
import { runtimeApiKeysQueryOptions } from '../api/queries';
import {
  lastUsedLabel,
  maskRuntimeKey,
  RUNTIME_KEY_NAME_MAX,
  sortRuntimeApiKeys,
  validateRuntimeKeyName
} from '../lib/keys';

/**
 * Project → Integrations → Runtime API keys: the credentials an external caller (website widget,
 * backend, Voiceflow-compatible client) sends as `Authorization: <key>` to the runtime endpoints
 * (`POST /state/user/{userId}/interact`, `POST /v4/sessions/{projectID}/...`). Backed by
 * `RuntimeApiKeyController` — list / issue / revoke. Every verb (including the list) is ADMIN+, so
 * a MEMBER gets an explanatory card instead of a 403. The plaintext secret exists only in the
 * create response: it is held in component state just long enough for the one-time dialog, then
 * dropped. Revoked keys stay listed, dimmed. Each key shows when it last authenticated
 * (`lastUsedAt`, accurate to the minute).
 *
 * Role gating is strict here, not optimistic like `access.can`: until the org role resolves we
 * render a skeleton and fire nothing, and only a resolved ADMIN/OWNER fetches the list — otherwise a
 * MEMBER would briefly fire the list call and flash its 403.
 *
 * Gaps (no backend field): no creator, no per-environment scoping — a key is valid for every
 * environment in the project.
 */
export function RuntimeApiKeysView({ orgId, projectId }: { orgId: string; projectId: string }) {
  const access = useOrgRole(orgId);
  const roleLoading = !access.known;
  const canManage = access.known && access.isAdmin;
  const { data, isPending, isError, error } = useQuery({ ...runtimeApiKeysQueryOptions(projectId), enabled: canManage });
  const keys = React.useMemo(() => sortRuntimeApiKeys(data ?? []), [data]);
  const revoke = useRevokeRuntimeApiKey(projectId);
  const [createOpen, setCreateOpen] = React.useState(false);
  const [createKey, setCreateKey] = React.useState(0);
  const [revealed, setRevealed] = React.useState<{ name: string; secret: string } | null>(null);
  const [revokeTarget, setRevokeTarget] = React.useState<RuntimeApiKeySummary | null>(null);

  function openCreate() {
    setCreateKey((k) => k + 1); // fresh form state on every open
    setCreateOpen(true);
  }

  function confirmRevoke() {
    if (!revokeTarget) return;
    revoke.mutate(revokeTarget.id, {
      onSuccess: () => {
        toast.success(`Revoked "${revokeTarget.name}"`);
        setRevokeTarget(null);
      },
      onError: (e) => toast.error(getErrorMessage(e, "Couldn't revoke the key."))
    });
  }

  return (
    <section aria-labelledby='runtime-keys-heading' className='flex flex-col gap-4'>
      <div className='bg-card border-border flex flex-col gap-4 rounded-card border px-5 py-[18px] sm:flex-row sm:items-start'>
        <div className='flex min-w-0 flex-1 items-start gap-3'>
          <span className='bg-primary-soft text-primary inline-flex size-10 shrink-0 items-center justify-center rounded-tile'>
            <Icons.key size={22} />
          </span>
          <div className='flex min-w-0 flex-1 flex-col gap-1'>
            <h2 id='runtime-keys-heading' className='text-ink text-sm font-medium'>
              Runtime API keys
            </h2>
            <div className='text-ink-3 text-body'>
              Let your own apps talk to this project&apos;s agents. Send the key as{' '}
              <span className='font-mono break-all'>Authorization: &lt;key&gt;</span> (no <span className='font-mono'>Bearer</span>{' '}
              prefix) to <span className='font-mono break-all'>POST /state/user/{'{userId}'}/interact</span> or{' '}
              <span className='font-mono break-all'>POST /v4/sessions/{'{projectID}'}/…</span>. A key works for every environment in
              this project.
            </div>
          </div>
        </div>
        {canManage && (
          <Button type='primary' className='self-start' icon={<Icons.add size={16} />} onClick={openCreate}>
            Create key
          </Button>
        )}
      </div>

      {roleLoading ? (
        <Skeleton active paragraph={{ rows: 3 }} />
      ) : !canManage ? (
        <div className='border-border-strong text-ink-4 flex items-center gap-2 rounded-card border border-dashed px-5 py-6 text-body'>
          <Icons.lock size={18} className='shrink-0' />
          {access.reason('ADMIN') ?? 'Only org admins can view and manage runtime API keys.'}
        </div>
      ) : isPending ? (
        <Skeleton active paragraph={{ rows: 3 }} />
      ) : isError ? (
        <div role='alert' className='bg-danger-soft text-danger-text rounded-card px-5 py-4 text-body'>
          {getErrorMessage(error, "Couldn't load runtime API keys.")}
        </div>
      ) : keys.length === 0 ? (
        <div className='border-border-strong flex flex-col items-center gap-2 rounded-card border border-dashed px-6 py-12 text-center'>
          <Icons.key size={22} className='text-ink-5' />
          <div className='text-ink text-sm font-medium'>No runtime API keys yet</div>
          <div className='text-ink-4 max-w-md text-body'>
            Create one for each app that calls this project, so you can revoke them independently.
          </div>
        </div>
      ) : (
        <ul aria-label='Runtime API keys' className='bg-card border-border divide-surface-sunken divide-y rounded-card border'>
          {keys.map((k) => (
            <li key={k.id} className={cn('flex items-center gap-3 px-4 py-3.5 sm:px-5', k.revokedAt && 'opacity-55')}>
              <div className='flex min-w-0 flex-1 flex-col gap-1 sm:flex-row sm:items-center sm:gap-4'>
                <div className='text-ink min-w-0 truncate font-semibold sm:w-56 sm:shrink-0'>{k.name}</div>
                <div className='text-ink-3 min-w-0 truncate font-mono text-meta sm:flex-1'>{maskRuntimeKey(k.keyPrefix)}</div>
                <div className='text-meta flex flex-wrap gap-x-3 gap-y-0.5 sm:w-44 sm:shrink-0 sm:flex-col sm:flex-nowrap'>
                  {k.revokedAt ? (
                    <Tooltip title={formatExactTime(k.revokedAt)}>
                      <span className='text-danger-text'>Revoked {formatRelativeTime(k.revokedAt)}</span>
                    </Tooltip>
                  ) : (
                    <Tooltip title={formatExactTime(k.createdAt)}>
                      <span className='text-ink-4'>Created {formatRelativeTime(k.createdAt)}</span>
                    </Tooltip>
                  )}
                  {k.lastUsedAt ? (
                    <Tooltip title={formatExactTime(k.lastUsedAt)}>
                      <span className='text-ink-3'>{lastUsedLabel(k.lastUsedAt, formatRelativeTime)}</span>
                    </Tooltip>
                  ) : (
                    <span className='text-ink-5'>{lastUsedLabel(null, formatRelativeTime)}</span>
                  )}
                </div>
              </div>
              <div className='flex w-6 shrink-0 justify-end'>
                {!k.revokedAt && (
                  <Dropdown
                    trigger={['click']}
                    menu={{
                      items: [
                        {
                          key: 'revoke',
                          label: 'Revoke key',
                          danger: true,
                          icon: <Icons.trash size={14} />,
                          onClick: () => setRevokeTarget(k)
                        }
                      ]
                    }}
                  >
                    <button type='button' aria-label={`Actions for ${k.name}`} className='text-ink-4 hover:text-ink flex'>
                      <Icons.dots size={18} />
                    </button>
                  </Dropdown>
                )}
              </div>
            </li>
          ))}
        </ul>
      )}

      <CreateRuntimeKeyModal
        key={createKey}
        projectId={projectId}
        open={createOpen}
        existing={keys}
        onClose={() => setCreateOpen(false)}
        onCreated={(name, secret) => {
          setCreateOpen(false);
          setRevealed({ name, secret });
        }}
      />
      <SecretOnceModal key={revealed?.secret ?? 'none'} revealed={revealed} onClose={() => setRevealed(null)} />
      <AlertModal
        isOpen={revokeTarget !== null}
        onClose={() => setRevokeTarget(null)}
        onConfirm={confirmRevoke}
        loading={revoke.isPending}
        title={`Revoke "${revokeTarget?.name}"?`}
        description='Apps using this key are rejected immediately. This cannot be undone — create a new key if access is needed again.'
        confirmLabel='Revoke'
      />
    </section>
  );
}

function CreateRuntimeKeyModal({
  projectId,
  open,
  existing,
  onClose,
  onCreated
}: {
  projectId: string;
  open: boolean;
  existing: readonly RuntimeApiKeySummary[];
  onClose: () => void;
  onCreated: (name: string, secret: string) => void;
}) {
  const create = useCreateRuntimeApiKey(projectId);
  const [name, setName] = React.useState('');
  const [error, setError] = React.useState<string>();

  function submit() {
    const invalid = validateRuntimeKeyName(name, existing);
    setError(invalid);
    if (invalid) return;
    create.mutate(name.trim(), {
      onSuccess: (issued) => onCreated(issued.summary.name, issued.plaintextValue),
      onError: (e) => toast.error(getErrorMessage(e, "Couldn't create the key."))
    });
  }

  return (
    <Modal
      styles={DIALOG_STYLES}
      width={480}
      open={open}
      onCancel={onClose}
      destroyOnHidden
      title={
        <ModalTitle
          icon={<Icons.key size={22} />}
          title='Create runtime API key'
          description='Name it after the app that will use it.'
        />
      }
      footer={
        <ModalFooter>
          <Button onClick={onClose}>Cancel</Button>
          <Button type='primary' loading={create.isPending} onClick={submit}>
            Create key
          </Button>
        </ModalFooter>
      }
    >
      <form
        noValidate
        onSubmit={(e) => {
          e.preventDefault();
          submit();
        }}
      >
        <label className='flex flex-col gap-1.5'>
          <span className='text-ink text-body font-medium'>Name</span>
          <Input
            autoFocus
            value={name}
            maxLength={RUNTIME_KEY_NAME_MAX}
            onChange={(e) => setName(e.target.value)}
            placeholder='Website widget'
            status={error ? 'error' : undefined}
          />
          {error ? (
            <span role='alert' className='text-danger-text text-xs'>
              {error}
            </span>
          ) : (
            <span className='text-ink-4 text-xs'>Only you and other admins see this name.</span>
          )}
        </label>
      </form>
    </Modal>
  );
}

function SecretOnceModal({
  revealed,
  onClose
}: {
  revealed: { name: string; secret: string } | null;
  onClose: () => void;
}) {
  // Remounted per secret (`key`), so the acknowledgement starts unchecked each time.
  const [ack, setAck] = React.useState(false);
  return (
    <Modal
      styles={DIALOG_STYLES}
      width={480}
      open={revealed !== null}
      closable={false}
      maskClosable={false}
      keyboard={false}
      destroyOnHidden
      title={
        <ModalTitle
          tone='success'
          icon={<Icons.circleCheck size={22} />}
          title='Key created'
          description={revealed ? `"${revealed.name}" is ready to use.` : undefined}
        />
      }
      footer={
        <ModalFooter
          hint={
            <Checkbox checked={ack} onChange={(e) => setAck(e.target.checked)} className='text-ink text-body'>
              I&apos;ve saved the key
            </Checkbox>
          }
        >
          <Button type='primary' disabled={!ack} onClick={onClose}>
            Done
          </Button>
        </ModalFooter>
      }
    >
      {revealed && (
        <div className='flex flex-col gap-3'>
          <CopyField label='Key' value={revealed.secret} />
          <div className='bg-warning-soft text-warning-text flex gap-2.5 rounded-input px-3 py-2.5 text-meta leading-normal'>
            <Icons.warning size={18} className='text-warning shrink-0' />
            <div className='flex-1'>
              Copy it now — you won&apos;t see this key again. Only its prefix is stored; if you lose it, revoke it and
              create a new one.
            </div>
          </div>
        </div>
      )}
    </Modal>
  );
}
