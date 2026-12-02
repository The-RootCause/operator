'use client';

import { useState } from 'react';
import { useMutation, useQueries, useQuery, useSuspenseQuery } from '@tanstack/react-query';
import { useRouter } from 'next/navigation';
import Link from 'next/link';
import { Dropdown, Tooltip } from 'antd';
import { toast } from 'sonner';
import { AlertModal } from '@/components/modal/alert-modal';
import { Icons } from '@/components/icons';
import { ModelIcon } from '@/components/icons/model-icon';
import { ProviderTile as BrandProviderTile } from '@/components/icons/provider-tile';
import { agentsQueryOptions } from '@/features/platform/agents/api/queries';
import { environmentsQueryOptions } from '@/features/platform/environments/api/queries';
import { cn, formatRelativeTime } from '@/lib/utils';
import { modelConfigsQueryOptions, orgApiKeysQueryOptions, providersQueryOptions } from '../api/queries';
import { useOrgRole } from '@/hooks/use-org-role';
import { useDeleteModelConfig } from '../api/mutations';
import { useTestResultStore } from '../test-result-store';
import type { LlmModelConfig, ProviderCatalogEntry } from '@/types/platform';

/**
 * Provider-card copy (label casing + one-line hint), keyed by catalog id. Providers the
 * design doesn't name fall back to the live catalog's label and example models.
 */
const PROVIDER_COPY: Record<string, { label: string; hint: string }> = {
  OPENAI: { label: 'OpenAI', hint: 'GPT-4o, 4.1, o-series' },
  ANTHROPIC: { label: 'Anthropic', hint: 'Claude models' },
  OLLAMA: { label: 'Ollama', hint: 'Local, no key' },
  OPENAI_COMPATIBLE: { label: 'OpenAI-compatible', hint: 'vLLM, LM Studio…' },
  AZURE_OPENAI: { label: 'Azure OpenAI', hint: 'Deployments' },
  BEDROCK: { label: 'Amazon Bedrock', hint: 'IAM credentials' }
};

/** Providers that run on the user's own host (shown as "Ollama · self-hosted"). */
const SELF_HOSTED = new Set(['OLLAMA', 'OPENAI_COMPATIBLE']);

/** Provider tile (real brand logo, `components/icons/provider-tile`), 28px in table rows by default. */
export function ProviderTile({ provider, size = 28 }: { provider: string; size?: number }) {
  return <BrandProviderTile provider={provider} size={size} />;
}

function ConnectionCell({ modelConfigId }: { modelConfigId: string }) {
  const cached = useTestResultStore((s) => s.results[modelConfigId]);
  if (!cached) {
    return <span className='text-ink-5'>Not tested this session</span>;
  }
  const ok = cached.result.success;
  return (
    <div className='flex min-w-0 flex-col gap-0.5'>
      <div className={cn('flex items-center gap-1.5 font-medium', ok ? 'text-success' : 'text-danger')}>
        <span className={cn('size-[7px] shrink-0 rounded-full', ok ? 'bg-success' : 'bg-danger')} />
        {ok ? 'Connected' : 'Test failed'}
      </div>
      <div className='text-ink-4 truncate text-label' title={ok ? undefined : cached.result.message}>
        {ok
          ? `${cached.result.latencyMs != null ? `${cached.result.latencyMs} ms · ` : ''}checked ${formatRelativeTime(new Date(cached.testedAt).toISOString())}`
          : cached.result.message}
      </div>
    </div>
  );
}

/**
 * Models page: a framed table — Model (provider tile + model name + provider),
 * API key (resolved name from the org's key list), Connection (this browser session's last
 * "Test connection" result — there is no server-side periodic health check, so the design's
 * "checked 4m ago" only appears once a test ran here), Fallback, Used by — and an "Add a provider"
 * card grid fed from the live `GET /providers` catalog, each card deep-linking into the create
 * modal with that provider preselected (`models/new?provider=…`).
 *
 * "Used by" is composed client-side: model configs are project-scoped, agents are env-scoped, so
 * this fetches every environment's agent list (`useQueries`) and groups agent names by
 * `modelConfigId`. KB embedding usage isn't included (it would need one KB fetch per environment).
 *
 * Edit/delete are unchanged (row menu → the route-driven editor modal / `AlertModal`).
 */
export function ModelConfigsTable({ orgId, projectId }: { orgId: string; projectId: string }) {
  const router = useRouter();
  const { data: modelConfigs } = useSuspenseQuery(modelConfigsQueryOptions(projectId));
  // Suspense (not `useQuery`): the editor modal on `models/[modelConfigId]` suspense-fetches the same
  // query during SSR, so a plain `useQuery` here rendered raw provider ids on the server but labels
  // on the client (hydration mismatch). Reading it the same way on both sides keeps them in sync.
  const { data: providers } = useSuspenseQuery(providersQueryOptions());
  // `GET /api-keys` is ADMIN-only: members don't fire it.
  const canReadKeys = useOrgRole(orgId).can('ADMIN');
  const { data: apiKeys = [] } = useQuery({ ...orgApiKeysQueryOptions(orgId), enabled: canReadKeys });
  const { data: environments = [], isPending: envsPending } = useQuery(environmentsQueryOptions(projectId));
  const agentQueries = useQueries({ queries: environments.map((e) => agentsQueryOptions(e.id)) });
  const deleteModelConfig = useDeleteModelConfig(projectId);
  const [deleteTarget, setDeleteTarget] = useState<LlmModelConfig | null>(null);

  const deleteMutation = useMutation({
    mutationFn: (id: string) => deleteModelConfig.mutateAsync(id),
    onSuccess: () => {
      toast.success('Model deleted');
      setDeleteTarget(null);
    },
    onError: () => toast.error("Couldn't delete this model. Try again.")
  });

  const usedBy = new Map<string, Set<string>>();
  for (const q of agentQueries) {
    for (const agent of q.data ?? []) {
      if (!agent.modelConfigId) continue;
      const set = usedBy.get(agent.modelConfigId) ?? new Set<string>();
      set.add(agent.name);
      usedBy.set(agent.modelConfigId, set);
    }
  }
  const agentsLoading = envsPending || agentQueries.some((q) => q.isPending);

  function providerLabel(providerId: string) {
    return providers.find((p) => p.id === providerId)?.label ?? providerId;
  }
  const configById = new Map(modelConfigs.map((c) => [c.id, c]));
  const basePath = `/orgs/${orgId}/projects/${projectId}/models`;

  const head = 'ap-eyebrow bg-surface-subtle py-[11px]';
  const cell = 'border-surface-sunken flex h-full min-w-0 flex-col justify-center gap-px border-t py-3.5';

  return (
    <div className='flex flex-col gap-5'>
      <div className='bg-card border-border relative overflow-x-auto rounded-card border'>
        <div className='grid min-w-[760px] grid-cols-[1.3fr_1fr_1.2fr_1fr_1.2fr_40px] items-center text-body'>
          <div className={cn(head, 'px-5')}>Model</div>
          <div className={head}>API key</div>
          <div className={head}>Connection</div>
          <div className={head}>Fallback</div>
          <div className={head}>Used by</div>
          <div className='bg-surface-subtle h-full' />
          {modelConfigs.length === 0 && (
            <div className='border-surface-sunken col-span-full flex flex-col items-center gap-1 border-t px-5 py-12 text-center'>
              <div className='text-ink text-sm font-medium'>No models yet</div>
              <div className='text-ink-4'>Agents in this project have nothing to run on until you add one.</div>
            </div>
          )}
          {modelConfigs.map((c) => {
            const key = c.apiKeyId ? apiKeys.find((k) => k.id === c.apiKeyId) : undefined;
            const fallback = c.fallbackModelConfigId ? configById.get(c.fallbackModelConfigId) : undefined;
            const names = [...(usedBy.get(c.id) ?? [])];
            return (
              <div key={c.id} className='contents'>
                <Link
                  href={`${basePath}/${c.id}`}
                  className='border-surface-sunken text-ink hover:text-ink flex min-w-0 items-center gap-3 border-t px-5 py-3.5'
                >
                  <ModelIcon model={c.modelName} provider={c.provider} size={28} />
                  <div className='flex min-w-0 flex-col gap-px'>
                    <div className='truncate font-medium'>{c.modelName}</div>
                    {c.slug && <div className='text-ink-4 truncate font-mono text-xs'>{c.slug}</div>}
                    <div className='text-ink-4 truncate text-xs' title={c.params?.baseUrl ?? undefined}>
                      {providerLabel(c.provider)}
                      {SELF_HOSTED.has(c.provider) ? ' · self-hosted' : ''}
                    </div>
                  </div>
                </Link>
                <div className={cell}>
                  {!c.apiKeyId ? (
                    <span className='text-ink-5'>Not required</span>
                  ) : (
                    <>
                      <div className='text-ink truncate'>{key?.name ?? 'Linked key'}</div>
                      {key?.revokedAt && <div className='text-danger-text text-label'>Revoked</div>}
                    </>
                  )}
                </div>
                <div className={cell}>
                  <ConnectionCell modelConfigId={c.id} />
                </div>
                <div className={cell}>
                  {!c.fallbackModelConfigId ? (
                    <span className='text-ink-5'>None</span>
                  ) : (
                    <Tooltip title={`After ${c.maxRetries ?? 3} failed attempts`}>
                      <span className='text-ink truncate'>{fallback?.modelName ?? 'Unknown model'}</span>
                    </Tooltip>
                  )}
                </div>
                <div className={cell}>
                  {agentsLoading && names.length === 0 ? (
                    <span className='text-ink-5'>…</span>
                  ) : names.length === 0 ? (
                    <span className='text-ink-5'>No agents</span>
                  ) : (
                    <span className='text-ink-3 truncate' title={names.join(', ')}>
                      {names.join(', ')}
                    </span>
                  )}
                </div>
                <div className={cn(cell, 'items-start')}>
                  <Dropdown
                    trigger={['click']}
                    menu={{
                      items: [
                        {
                          key: 'edit',
                          label: 'Edit',
                          icon: <Icons.edit size={14} />,
                          onClick: () => router.push(`${basePath}/${c.id}`)
                        },
                        {
                          key: 'delete',
                          label: 'Delete',
                          danger: true,
                          icon: <Icons.trash size={14} />,
                          onClick: () => setDeleteTarget(c)
                        }
                      ]
                    }}
                  >
                    <button type='button' aria-label='Model actions' className='text-ink-4 hover:text-ink flex'>
                      <Icons.dots size={18} />
                    </button>
                  </Dropdown>
                </div>
              </div>
            );
          })}
        </div>
      </div>

      <section className='flex flex-col gap-3'>
        <div className='flex flex-wrap items-baseline gap-x-2.5 gap-y-1'>
          <h2 className='text-ink text-stat font-semibold tracking-tight'>Add a provider</h2>
          <span className='text-ink-4 text-body'>
            Each connection can be tested before you save, and keys are stored once on the organization.
          </span>
        </div>
        <div className='grid grid-cols-2 gap-3 md:grid-cols-3 xl:grid-cols-6'>
          {providers.map((p) => (
            <ProviderCard key={p.id} provider={p} href={`${basePath}/new?provider=${p.id}`} />
          ))}
        </div>
      </section>

      <AlertModal
        isOpen={deleteTarget !== null}
        onClose={() => setDeleteTarget(null)}
        onConfirm={() => deleteTarget && deleteMutation.mutate(deleteTarget.id)}
        loading={deleteMutation.isPending}
        title='Delete this model?'
        description={
          deleteTarget
            ? `${providerLabel(deleteTarget.provider)} / ${deleteTarget.modelName} will be removed from this project. Any agent still referencing it will break until it's repointed at another model.`
            : undefined
        }
        confirmLabel='Delete'
      />
    </div>
  );
}

function ProviderCard({ provider, href }: { provider: ProviderCatalogEntry; href: string }) {
  const copy = PROVIDER_COPY[provider.id];
  const hint = provider.comingSoon
    ? 'Coming soon'
    : copy
      ? copy.hint
      : provider.exampleModelNames.length
      ? provider.exampleModelNames.slice(0, 3).join(', ')
      : provider.requiresApiKey
        ? 'API key'
        : 'No key needed';
  const body = (
    <>
      <ProviderTile provider={provider.id} size={32} />
      <div className='flex min-w-0 flex-col gap-0.5'>
        <div className='text-ink truncate text-sm font-medium'>{copy?.label ?? provider.label}</div>
        <div className='text-ink-4 truncate text-xs'>{hint}</div>
      </div>
    </>
  );
  const box = 'bg-card border-border flex flex-col gap-3 rounded-tile border p-4';
  if (provider.comingSoon) {
    return <div className={cn(box, 'opacity-55')}>{body}</div>;
  }
  return (
    <Link
      href={href}
      className={cn(box, 'hover:border-border-strong transition-shadow hover:shadow-sm')}
    >
      {body}
    </Link>
  );
}
