'use client';

import * as React from 'react';
import { useQuery, useSuspenseQuery } from '@tanstack/react-query';
import { environmentQueryOptions } from '@/features/platform/environments/api/queries';
import { Button, Dropdown, Tooltip } from 'antd';
import { toast } from 'sonner';
import { AlertModal } from '@/components/modal/alert-modal';
import { Icons } from '@/components/icons';
import { formatExactTime, formatRelativeTime } from '@/lib/utils';
import { cn } from '@/lib/utils';
import { getErrorMessage } from '@/lib/platform-api/errors';
import { useDeleteWebhook, useRotateWebhookSecret, useUpdateWebhook } from '../api/mutations';
import { webhooksQueryOptions } from '../api/queries';
import { EditWebhookModal, WebhookSecretRevealModal } from './create-webhook-drawer';
import type { WebhookEventType, WebhookSubscription } from '@/types/platform';
import { ServiceIcon } from '@/components/icons/type-icons';

/**
 * Webhooks page body, two equal columns: endpoint cards (the selected one gets the
 * design's 1.5px ink border; mono URL, enabled status, event chips, added/updated times, row menu
 * with enable/disable + delete) and a "Signing secret" card on the left; "Recent deliveries" on the
 * right. The right card's dark panel shows exactly what the dispatcher sends
 * (`WebhookAsyncDispatcher` headers `X-Webhook-Event` / `X-Webhook-Signature: sha256=<hex>`, and
 * `WebhookDeliveryService`'s envelope keys) for the selected endpoint — a format reference, not a
 * fabricated delivery.
 *
 * Gaps vs. the design, for lack of an endpoint: the "Recent deliveries" log + response preview
 * (delivery history is recorded server-side but no `GET` exposes it) and per-endpoint "last
 * delivery / success rate".
 *
 * Row menu: Edit (URL + events, `EditWebhookModal` → `PUT`), enable/disable, delete. The "Signing
 * secret" card is the SELECTED endpoint's (secrets are per endpoint) and is hidden when there are
 * none; its Rotate button calls `POST .../{id}/rotate-secret` after a confirm and reveals the new
 * secret once in `WebhookSecretRevealModal`.
 */
export function WebhooksTable({ envId, createTrigger }: { envId: string; createTrigger?: React.ReactNode }) {
  const { data: webhooks } = useSuspenseQuery(webhooksQueryOptions(envId));
  const updateWebhook = useUpdateWebhook(envId);
  const deleteWebhook = useDeleteWebhook(envId);
  const [deleteTarget, setDeleteTarget] = React.useState<WebhookSubscription | null>(null);
  const [selectedId, setSelectedId] = React.useState<string | null>(null);
  const [editTarget, setEditTarget] = React.useState<WebhookSubscription | null>(null);
  const [rotateTarget, setRotateTarget] = React.useState<WebhookSubscription | null>(null);
  const [rotatedSecret, setRotatedSecret] = React.useState<string | null>(null);
  const rotateSecret = useRotateWebhookSecret(envId);
  const { data: env } = useQuery(environmentQueryOptions(envId));

  function handleConfirmRotate() {
    if (!rotateTarget) return;
    rotateSecret.mutate(rotateTarget.id, {
      onSuccess: (result) => {
        setRotateTarget(null);
        setRotatedSecret(result.secret);
      },
      onError: (error) => toast.error(getErrorMessage(error, "Couldn't rotate the secret. Try again."))
    });
  }

  function handleToggleEnabled(webhook: WebhookSubscription) {
    updateWebhook.mutate(
      {
        id: webhook.id,
        input: {
          url: webhook.url,
          eventTypes: webhook.eventTypes as WebhookEventType[],
          enabled: !webhook.enabled
        }
      },
      {
        onSuccess: () => toast.success(webhook.enabled ? 'Webhook disabled' : 'Webhook enabled'),
        // e.g. re-enabling an endpoint whose URL the server now refuses (private/metadata target).
        onError: (error) => toast.error(getErrorMessage(error, "Couldn't update webhook. Try again."))
      }
    );
  }

  function handleConfirmDelete() {
    if (!deleteTarget) return;
    deleteWebhook.mutate(deleteTarget.id, {
      onSuccess: () => {
        toast.success('Webhook deleted');
        setDeleteTarget(null);
      },
      onError: () => toast.error("Couldn't delete webhook. Try again.")
    });
  }

  const selected = webhooks.find((w) => w.id === selectedId) ?? webhooks[0];
  const path = (() => {
    try {
      return selected ? new URL(selected.url).pathname : '/';
    } catch {
      return '/';
    }
  })();
  const sampleEvent = selected?.eventTypes[0] ?? 'message.sent';
  const envelope: [string, string][] = [
    ['event', `"${sampleEvent}"`],
    ['timestamp', '"<ISO-8601>"'],
    ['environmentId', `"${envId.slice(0, 8)}…"`],
    ['environmentAlias', `"${env?.name ?? '…'}"`],
    ['conversationId', '"<uuid>"'],
    ['agentId', '"<uuid>"'],
    ['data', '{ … }']
  ];

  return (
    <div className='grid min-h-0 flex-1 gap-5 lg:grid-cols-2'>
      <div className='flex min-w-0 flex-col gap-4'>
        {webhooks.length === 0 ? (
          <div className='border-border-strong flex flex-col items-center gap-2 rounded-card border border-dashed px-6 py-12 text-center'>
            <Icons.webhook size={22} className='text-ink-5' />
            <div className='text-ink text-sm font-medium'>No endpoints yet</div>
            <div className='text-ink-4 max-w-sm text-body'>
              Add an endpoint to get a signed POST whenever a conversation starts, a message is sent, or a tool is
              called.
            </div>
            {createTrigger && <div className='mt-2'>{createTrigger}</div>}
          </div>
        ) : (
          webhooks.map((w) => {
            const isSelected = w.id === selected?.id;
            return (
              <div
                key={w.id}
                role='button'
                tabIndex={0}
                onClick={() => setSelectedId(w.id)}
                onKeyDown={(e) => e.key === 'Enter' && setSelectedId(w.id)}
                className={cn(
                  'group bg-card flex cursor-pointer flex-col gap-3 rounded-card px-5 py-[18px]',
                  isSelected ? 'border-ink border-[1.5px]' : 'border-border border'
                )}
              >
                <div className='flex items-center gap-2.5'>
                  <ServiceIcon url={w.url} size={18} fallback={<Icons.webhook size={18} className='text-ink-4 shrink-0' />} />
                  <div className='text-ink min-w-0 flex-1 truncate font-mono text-sm font-medium' title={w.url}>
                    {w.url}
                  </div>
                  <div
                    className={cn(
                      'flex shrink-0 items-center gap-1.5 text-xs',
                      w.enabled ? 'text-success' : 'text-ink-4'
                    )}
                  >
                    <span className={cn('size-[7px] rounded-full', w.enabled ? 'bg-success' : 'bg-ink-6')} />
                    {updateWebhook.isPending && updateWebhook.variables?.id === w.id
                      ? 'Saving…'
                      : w.enabled
                        ? 'Enabled'
                        : 'Disabled'}
                  </div>
                  {/* stopPropagation: the menu shouldn't also select the card. */}
                  <span onClick={(e) => e.stopPropagation()} onKeyDown={(e) => e.stopPropagation()} role='presentation'>
                    <Dropdown
                      trigger={['click']}
                      menu={{
                        items: [
                          {
                            key: 'edit',
                            label: 'Edit endpoint',
                            icon: <Icons.edit size={14} />,
                            onClick: () => setEditTarget(w)
                          },
                          {
                            key: 'toggle',
                            label: w.enabled ? 'Disable endpoint' : 'Enable endpoint',
                            icon: w.enabled ? <Icons.pause size={14} /> : <Icons.play size={14} />,
                            onClick: () => handleToggleEnabled(w)
                          },
                          {
                            key: 'delete',
                            label: 'Delete endpoint',
                            danger: true,
                            icon: <Icons.trash size={14} />,
                            onClick: () => setDeleteTarget(w)
                          }
                        ]
                      }}
                    >
                      <button
                        type='button'
                        aria-label='Endpoint actions'
                        className='text-ink-4 hover:text-ink flex opacity-0 group-hover:opacity-100 focus-visible:opacity-100 aria-expanded:opacity-100'
                      >
                        <Icons.dots size={18} />
                      </button>
                    </Dropdown>
                  </span>
                </div>
                <div className='flex flex-wrap gap-1.5 text-xs'>
                  {w.eventTypes.map((t) => (
                    <span key={t} className='border-border text-ink rounded-full border px-2 py-0.5'>
                      {t}
                    </span>
                  ))}
                </div>
                <div className='text-ink-3 flex gap-5 text-meta'>
                  <div>
                    Added{' '}
                    <Tooltip title={formatExactTime(w.createdAt)}>
                      <span className='text-ink'>{formatRelativeTime(w.createdAt)}</span>
                    </Tooltip>
                  </div>
                  {w.updatedAt && w.updatedAt !== w.createdAt && (
                    <div>
                      Updated <span className='text-ink'>{formatRelativeTime(w.updatedAt)}</span>
                    </div>
                  )}
                </div>
              </div>
            );
          })
        )}

        {/* Each endpoint has its OWN secret, so this card belongs to the selected endpoint and
            disappears with the last one (it used to linger, page-level, after a delete). */}
        {selected && (
          <div className='bg-card border-border flex flex-col gap-3 rounded-card border px-5 py-[18px]'>
            <div className='flex min-w-0 items-baseline gap-2'>
              <div className='text-ink shrink-0 text-sm font-medium'>Signing secret</div>
              <div className='text-ink-4 min-w-0 truncate font-mono text-xs' title={selected.url}>
                {selected.url}
              </div>
            </div>
            <div className='flex items-center gap-2'>
              <div className='border-border bg-surface-subtle text-ink-3 flex h-9 min-w-0 flex-1 items-center truncate rounded-button border px-2.5 font-mono text-meta'>
                whsec_••••••••••••••••
              </div>
              <Button
                className='rounded-button h-9'
                loading={rotateSecret.isPending && rotateSecret.variables === selected.id}
                onClick={() => setRotateTarget(selected)}
              >
                Rotate
              </Button>
            </div>
            <div className='text-ink-4 text-xs leading-normal'>
              The secret is shown only once — when you add the endpoint or rotate it. Verify the{' '}
              <span className='font-mono'>X-Webhook-Signature</span> header with HMAC-SHA256.
            </div>
          </div>
        )}
      </div>

      <div className='bg-card border-border flex min-w-0 flex-col overflow-hidden rounded-card border'>
        <div className='border-surface-sunken flex items-center justify-between border-b px-5 py-3.5'>
          <div className='text-ink text-sm font-medium'>Recent deliveries</div>
          <div className='text-ink-4 text-xs'>Not exposed by the API yet</div>
        </div>
        <div className='text-ink-4 px-5 py-3 text-body'>
          Deliveries are recorded server-side, but no endpoint returns them yet. Each one is sent like this:
        </div>
        <div className='bg-inverse text-inverse-foreground mx-5 mt-3 mb-5 flex-1 rounded-input p-3.5 font-mono text-xs leading-[1.7] whitespace-pre'>
          <div>POST {path} · signed</div>
          <div>X-Webhook-Event: {sampleEvent}</div>
          <div>X-Webhook-Signature: sha256=&lt;hex&gt;</div>
          <br />
          <div>{'{'}</div>
          {envelope.map(([k, v], i) => (
            <div key={k}>
              {'  '}
              <span className='text-brand-bright'>&quot;{k}&quot;</span>: {v}
              {i < envelope.length - 1 ? ',' : ''}
            </div>
          ))}
          <div>{'}'}</div>
        </div>
      </div>

      <AlertModal
        isOpen={deleteTarget !== null}
        onClose={() => setDeleteTarget(null)}
        onConfirm={handleConfirmDelete}
        loading={deleteWebhook.isPending}
        title='Delete webhook?'
        description='This immediately stops delivery to this URL. This cannot be undone.'
        confirmLabel='Delete'
      />
      <AlertModal
        isOpen={rotateTarget !== null}
        onClose={() => setRotateTarget(null)}
        onConfirm={handleConfirmRotate}
        loading={rotateSecret.isPending}
        title='Rotate signing secret?'
        description='A new secret is issued and the current one stops verifying immediately. Update your receiver right after.'
        confirmLabel='Rotate'
      />
      <WebhookSecretRevealModal secret={rotatedSecret} onClose={() => setRotatedSecret(null)} />
      <EditWebhookModal envId={envId} webhook={editTarget} onClose={() => setEditTarget(null)} />
    </div>
  );
}
