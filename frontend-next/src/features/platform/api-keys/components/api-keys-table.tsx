'use client';

import * as React from 'react';
import { useQueries, useQuery, useSuspenseQuery } from '@tanstack/react-query';
import { Dropdown, Tooltip } from 'antd';
import { toast } from 'sonner';
import { Icons } from '@/components/icons';
import { AlertModal } from '@/components/modal/alert-modal';
import { modelConfigsQueryOptions } from '@/features/platform/model-configs/api/queries';
import { ProviderTile } from '@/features/platform/model-configs/components/model-configs-table';
import { projectsQueryOptions } from '@/features/platform/projects/api/queries';
import { formatExactTime, formatRelativeTime } from '@/lib/utils';
import { useRevokeApiKey } from '../api/mutations';
import { apiKeysQueryOptions, providersQueryOptions, sessionUserQueryOptions } from '../api/queries';
import type { ApiKeySummary } from '@/types/platform';

/**
 * Org API keys: a framed grid — Key (provider tile / terminal tile + name + provider),
 * Scope pill, Used by, Created by (avatar + principal), Last used, row menu (Revoke). Revoked keys
 * stay listed, dimmed, with their revoke time.
 *
 * "Used by" is composed client-side (no relation on the DTO): every project's model configs
 * (`GET /orgs/{orgId}/projects` → `GET /projects/{id}/model-configs`) grouped by `apiKeyId`. A
 * platform-scoped key shows "Public API" — which callers used it isn't recorded.
 *
 * Gaps vs. the design: `ApiKeySummary` has no key prefix/suffix (the `sk-…123` hint), and
 * `lastUsedAt` carries no success/failure state ("Rejected 4m ago").
 */
function initials(who: string) {
  const parts = who.split(/[\s@._-]+/).filter(Boolean);
  return ((parts[0]?.[0] ?? '?') + (parts[1]?.[0] ?? '')).toUpperCase();
}

export function ApiKeysTable({ orgId }: { orgId: string }) {
  const { data: keys } = useSuspenseQuery(apiKeysQueryOptions(orgId));
  const { data: providers = [] } = useQuery(providersQueryOptions());
  const { data: projects = [] } = useQuery(projectsQueryOptions(orgId));
  const { data: me } = useQuery(sessionUserQueryOptions());
  const who = (principal: string) =>
    me?.id && principal === me.id ? (me.name ?? me.email ?? principal) : principal;
  const configQueries = useQueries({ queries: projects.map((p) => modelConfigsQueryOptions(p.id)) });
  const revokeKey = useRevokeApiKey(orgId);
  const [revokeTarget, setRevokeTarget] = React.useState<ApiKeySummary | null>(null);

  const usedBy = new Map<string, string[]>();
  for (const q of configQueries) {
    for (const c of q.data ?? []) {
      if (!c.apiKeyId) continue;
      usedBy.set(c.apiKeyId, [...(usedBy.get(c.apiKeyId) ?? []), c.modelName]);
    }
  }

  function handleConfirmRevoke() {
    if (!revokeTarget) return;
    revokeKey.mutate(revokeTarget.id, {
      onSuccess: () => {
        toast.success(`Revoked "${revokeTarget.name}"`);
        setRevokeTarget(null);
      },
      onError: () => toast.error('Failed to revoke API key')
    });
  }

  const head = 'ap-eyebrow bg-surface-subtle py-[11px]';
  const cell = 'border-surface-sunken flex h-full min-w-0 items-center border-t';

  return (
    <>
      <div className='bg-card border-border relative overflow-x-auto rounded-card border'>
        {/* CSS grid, so ARIA table roles carry the semantics: rows are `display:contents`
            wrappers, which keep their role in the accessibility tree. */}
        <div role='table' aria-label='API keys' className='grid min-w-[760px] grid-cols-[1.4fr_110px_1fr_140px_140px_40px] items-center text-body'>
          <div role='row' className='contents'>
            <div role='columnheader' className={`${head} px-5`}>Key</div>
            <div role='columnheader' className={head}>Scope</div>
            <div role='columnheader' className={head}>Used by</div>
            <div role='columnheader' className={head}>Created by</div>
            <div role='columnheader' className={head}>Last used</div>
            {/* `relative`: keeps the absolutely-positioned sr-only label inside the scrolling card
                (otherwise it escapes to the page and adds horizontal page scroll on narrow screens). */}
            <div role='columnheader' className='bg-surface-subtle relative h-full'>
              <span className='sr-only'>Actions</span>
            </div>
          </div>
          {keys.length === 0 && (
            <div role='row' className='border-surface-sunken col-span-full flex flex-col items-center gap-1 border-t px-5 py-12 text-center'>
              <div className='text-ink text-sm font-medium'>No API keys yet</div>
              <div className='text-ink-4'>Add one to let this org call an LLM provider or the platform API.</div>
            </div>
          )}
          {keys.map((k) => {
            const providerLabel = k.provider ? (providers.find((p) => p.id === k.provider)?.label ?? k.provider) : null;
            const models = usedBy.get(k.id) ?? [];
            const dim = k.revokedAt ? 'opacity-55' : '';
            return (
              <div key={k.id} role='row' className='contents'>
                <div role='cell' className={`border-surface-sunken flex min-w-0 items-center gap-3 border-t px-5 py-3.5 ${dim}`}>
                  {k.scope === 'PROVIDER' && k.provider ? (
                    <ProviderTile provider={k.provider} size={32} />
                  ) : (
                    <span className='bg-primary-soft text-primary inline-flex size-8 shrink-0 items-center justify-center rounded-input'>
                      <Icons.terminal size={18} />
                    </span>
                  )}
                  <div className='flex min-w-0 flex-col gap-0.5'>
                    <div className='text-ink truncate font-semibold'>{k.name}</div>
                    {k.revokedAt ? (
                      <div className='text-danger-text text-label' title={formatExactTime(k.revokedAt)}>
                        Revoked {formatRelativeTime(k.revokedAt)}
                      </div>
                    ) : (
                      <div className='text-ink-5 truncate text-label'>{providerLabel ?? 'Platform API'}</div>
                    )}
                  </div>
                </div>
                <div role='cell' className={`${cell} ${dim}`}>
                  <span
                    className={
                      k.scope === 'PROVIDER'
                        ? 'bg-brand-soft text-brand-text rounded-full px-2 py-0.5 text-label'
                        : 'bg-primary-soft text-primary-text rounded-full px-2 py-0.5 text-label'
                    }
                  >
                    {k.scope === 'PROVIDER' ? 'Provider' : 'Platform'}
                  </span>
                </div>
                <div role='cell' className={`${cell} text-ink-2 gap-1.5 ${dim}`}>
                  {k.scope === 'PROVIDER' ? (
                    models.length ? (
                      <>
                        <Icons.models size={16} className='text-ink-4 shrink-0' />
                        <span className='truncate' title={models.join(', ')}>
                          {models.join(', ')}
                        </span>
                      </>
                    ) : (
                      <span className='text-ink-5'>No models</span>
                    )
                  ) : (
                    <>
                      <Icons.code size={16} className='text-ink-4 shrink-0' />
                      Public API
                    </>
                  )}
                </div>
                <div role='cell' className={`${cell} text-ink gap-2 ${dim}`}>
                  <span className='bg-avatar text-avatar-foreground inline-flex size-[22px] shrink-0 items-center justify-center rounded-full text-2xs leading-none font-semibold'>
                    {initials(who(k.createdByPrincipal))}
                  </span>
                  <span className='truncate' title={k.createdByPrincipal}>
                    {who(k.createdByPrincipal)}
                  </span>
                </div>
                <div role='cell' className={`${cell} text-meta`}>
                  {k.lastUsedAt ? (
                    <Tooltip title={formatExactTime(k.lastUsedAt)}>
                      <span className='text-ink-2'>{formatRelativeTime(k.lastUsedAt)}</span>
                    </Tooltip>
                  ) : (
                    <span className='text-ink-5'>Never</span>
                  )}
                </div>
                <div role='cell' className={cell}>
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
                      <button type='button' aria-label='Key actions' className='text-ink-4 hover:text-ink flex'>
                        <Icons.dots size={18} />
                      </button>
                    </Dropdown>
                  )}
                </div>
              </div>
            );
          })}
        </div>
      </div>
      <AlertModal
        isOpen={revokeTarget !== null}
        onClose={() => setRevokeTarget(null)}
        onConfirm={handleConfirmRevoke}
        loading={revokeKey.isPending}
        title={`Revoke "${revokeTarget?.name}"?`}
        description='This immediately disables the key. Anything using it to authenticate will stop working. This cannot be undone.'
        confirmLabel='Revoke'
      />
    </>
  );
}
