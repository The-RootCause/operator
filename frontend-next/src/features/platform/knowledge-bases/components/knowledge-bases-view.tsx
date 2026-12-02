'use client';

import PageContainer from '@/components/layout/page-container';
import { Icons } from '@/components/icons';
import { Callout, Eyebrow, Pill } from '@/components/platform/ds';
import { SYNC_STATUS_LABEL } from '@/components/platform/status-colors';
import { modelConfigsQueryOptions, providersQueryOptions } from '@/features/platform/model-configs/api/queries';
import { getErrorMessage } from '@/lib/platform-api/errors';
import { formatRelativeTime } from '@/lib/utils';
import type { KnowledgeBaseDetail } from '@/types/platform';
import { useIsMutating, useQuery } from '@tanstack/react-query';
import { Alert, Button, Skeleton } from 'antd';
import { environmentKnowledgeBaseQueryOptions } from '../api/queries';
import { kbReindexingMutationKey, useCreateEnvironmentKnowledgeBase } from '../api/mutations';
import { toast } from 'sonner';
import { useKbAddContentModal } from './kb-add-content-modal';
import { KbTestQueryPanel } from './kb-test-query-drawer';
import { useKnowledgeBaseSettingsModal } from './knowledge-base-settings-modal';
import { KbSourcesTable } from './kb-sources-table';
import { ReindexButton } from './reindex-button';
import { useLastReindexOutcome } from '../api/use-last-reindex';
import { ModelIcon } from '@/components/icons/model-icon';

/**
 * The workspace for the environment's ONE knowledge base. `GET .../knowledge-base`
 * (singular) is read-only and answers `null` (200) when the environment has none yet; the page then
 * shows an empty state whose "Create knowledge base" button is the explicit create
 * (`POST .../knowledge-bases`, a kb.yaml commit or a pull request). Loading a page never creates one.
 *
 * Layout (2026-11 redesign): page header = KB slug + a live "N sources · M documents · last
 * indexed" line, with Settings / Add sources actions; left column = status callout, framed sources
 * table and a dashed "add sources" drop target (opens the existing Add sources modal — it is a
 * click target, not a real drag-and-drop zone); right rail = the Test retrieval panel docked inline
 * (was a 720px Modal) plus an Embedding summary resolved from the project's model configs.
 *
 * The design's "Indexing is paused because the embedding model is unreachable" banner has no
 * backend signal to drive it (no per-KB health/last-error field) — the only callouts shown are
 * the honest ones: no embedding model configured, and reindex in flight (client mutation cache,
 * see `SyncStatusPill`).
 *
 * Deliberately `useQuery`, not `useSuspenseQuery`: `getEnvironmentKnowledgeBase` throws the raw
 * `platformApi` error body on a non-2xx response, which a suspense query would throw to an error
 * boundary this route tree doesn't have (it rendered as "[object Object]"). Handling `isError`
 * inline surfaces a readable message instead.
 */
export function KnowledgeBasesView({ envId, projectId }: { envId: string; projectId: string }) {
  const { data: kb, isLoading, isError, error } = useQuery(environmentKnowledgeBaseQueryOptions(envId));

  if (isLoading) {
    return (
      <PageContainer pageTitle='Knowledge base'>
        <Skeleton active paragraph={{ rows: 6 }} />
      </PageContainer>
    );
  }

  if (isError) {
    return (
      <PageContainer pageTitle='Knowledge base'>
        <Alert
          type='error'
          showIcon
          message="Could not load this environment's knowledge base"
          description={getErrorMessage(error, 'An unexpected error occurred. Please try again.')}
        />
      </PageContainer>
    );
  }

  if (!kb) {
    return <NoKnowledgeBaseYet envId={envId} />;
  }

  return <KnowledgeBaseWorkspace envId={envId} projectId={projectId} kb={kb} />;
}

/**
 * Empty state for an environment without a knowledge base. Creating one is an explicit action:
 * the backend picks an embedding-capable model config when one exists (changeable in Settings).
 * On a protected environment the create opens a pull request instead of committing.
 */
function NoKnowledgeBaseYet({ envId }: { envId: string }) {
  const create = useCreateEnvironmentKnowledgeBase(envId);

  function handleCreate() {
    create.mutate(undefined, {
      onSuccess: (result) => {
        if (result.pendingPrUrl) {
          toast.success('Pull request opened to create the knowledge base');
        } else {
          toast.success('Knowledge base created');
        }
      }
    });
  }

  return (
    <PageContainer pageTitle='Knowledge base'>
      <div className='border-border-strong flex flex-col items-center gap-3 rounded-card border-[1.5px] border-dashed px-6 py-12 text-center'>
        <Icons.page size={24} className='text-ink-4' />
        <div className='text-ink text-sm font-medium'>This environment has no knowledge base yet</div>
        <p className='text-ink-3 max-w-md text-body'>
          Create one to add articles, PDFs and URLs that agents can retrieve from. It is saved as a definition
          (<span className='font-mono'>knowledge/knowledge-base/kb.yaml</span>) like any other change.
        </p>
        {create.isError && (
          <Alert
            type='error'
            showIcon
            className='max-w-md text-left'
            message="Couldn't create the knowledge base"
            description={getErrorMessage(create.error, 'An unexpected error occurred. Please try again.')}
          />
        )}
        {create.data?.pendingPrUrl ? (
          <a href={create.data.pendingPrUrl} target='_blank' rel='noreferrer' className='text-primary text-body hover:underline'>
            View the pull request
          </a>
        ) : (
          <Button type='primary' loading={create.isPending} onClick={handleCreate}>
            Create knowledge base
          </Button>
        )}
      </div>
    </PageContainer>
  );
}

/**
 * No server-persisted "reindex in progress" status exists — "Reindexing" shows while the Settings
 * modal's reindex (or its reindex-triggering save) is genuinely in flight, sourced from the
 * client's own mutation cache (real signal, not simulated).
 */
function SyncStatusPill({ envId, kb }: { envId: string; kb: KnowledgeBaseDetail }) {
  const isReindexing = useIsMutating({ mutationKey: kbReindexingMutationKey(envId, kb.id) }) > 0;
  if (isReindexing) {
    return (
      <Pill tone='warning' icon={<Icons.refresh size={12} className='animate-spin' />}>
        Reindexing
      </Pill>
    );
  }
  const tone = kb.syncStatus === 'CLEAN' ? 'neutral' : kb.syncStatus === 'CONFLICT' ? 'danger' : 'warning';
  return <Pill tone={tone}>{SYNC_STATUS_LABEL[kb.syncStatus]}</Pill>;
}

/**
 * The amber "Indexing is paused" banner (22px glyph, 14px/500 title, 13px/1.5 body, 32px
 * actions). Two honest triggers only: the KB has no embedding model, or the last re-index run in
 * the current browser session failed (`useLastReindexOutcome` — the backend keeps no persisted health/last-error
 * field, so a failure from before a reload can't be shown).
 */
function IndexingPausedBanner({
  envId,
  kb,
  modelLabel,
  onChangeModel
}: {
  envId: string;
  kb: KnowledgeBaseDetail;
  modelLabel: string | null;
  onChangeModel: () => void;
}) {
  const last = useLastReindexOutcome(envId, kb.id);
  const noModel = !kb.embeddingModelConfigId;
  if (!noModel && !last?.failed) return null;

  return (
    <div className='bg-warning-soft border-warning-border flex items-start gap-3.5 rounded-card border px-[18px] py-4'>
      <Icons.warning size={22} className='text-warning shrink-0' />
      <div className='flex min-w-0 flex-1 flex-col gap-1'>
        <div className='text-warning-text text-sm font-medium'>
          {noModel
            ? 'Indexing is paused because no embedding model is selected'
            : 'Indexing is paused because the last re-index failed'}
        </div>
        <div className='text-warning-text text-body leading-normal'>
          {noModel ? (
            'Sources can be added, but nothing is indexed or retrievable until this knowledge base has an embedding model.'
          ) : (
            <>
              {modelLabel && <b className='font-medium'>{modelLabel}</b>}
              {modelLabel ? ' failed ' : 'Failed '}
              {formatRelativeTime(new Date(last!.at).toISOString())}
              {last!.message ? `: ${last!.message}${/[.…]$/.test(last!.message) ? '' : '.'}` : '.'} Check that the
              provider is reachable, or switch to another embedding model.
            </>
          )}
        </div>
      </div>
      <div className='flex shrink-0 gap-2'>
        {!noModel && <ReindexButton envId={envId} kb={kb} label='Retry now' className='border-warning-border' />}
        <Button type='primary' size='small' className='rounded-button h-8 px-3 text-meta font-medium' onClick={onChangeModel}>
          {noModel ? 'Choose model' : 'Change model'}
        </Button>
      </div>
    </div>
  );
}

function KnowledgeBaseWorkspace({
  envId,
  projectId,
  kb
}: {
  envId: string;
  projectId: string;
  kb: KnowledgeBaseDetail;
}) {
  const settingsModal = useKnowledgeBaseSettingsModal({ envId, projectId, kb });
  const addContentModal = useKbAddContentModal({ envId, kbId: kb.id, kbName: kb.slug });
  const { data: modelConfigs } = useQuery(modelConfigsQueryOptions(projectId));
  const { data: providers } = useQuery(providersQueryOptions());

  const embeddingModel = modelConfigs?.find((m) => m.id === kb.embeddingModelConfigId);
  const providerLabel = embeddingModel
    ? (providers?.find((p) => p.id === embeddingModel.provider)?.label ?? embeddingModel.provider)
    : null;
  const documents = kb.sources.reduce((n, s) => n + s.documentCount, 0);
  const failed = kb.sources.reduce((n, s) => n + s.failedCount, 0);

  const isReindexing = useIsMutating({ mutationKey: kbReindexingMutationKey(envId, kb.id) }) > 0;
  const showStatus = isReindexing || kb.syncStatus !== 'CLEAN';

  return (
    <PageContainer>
      <div className='-mx-4 -mt-6 -mb-8 flex min-h-0 flex-1 flex-col md:-mx-8 md:-mt-7 lg:flex-row'>
        <div className='flex min-w-0 flex-1 flex-col gap-5 px-4 pt-6 pb-8 md:px-8 md:pt-7'>
          <div className='flex flex-wrap items-end justify-between gap-x-4 gap-y-3'>
            <div className='flex min-w-0 flex-col gap-2'>
              <div className='flex items-center gap-2.5'>
                <h2 className='text-ink truncate text-display leading-none font-semibold tracking-snug'>
                  {kb.slug}
                </h2>
                {showStatus && <SyncStatusPill envId={envId} kb={kb} />}
              </div>
              <div className='text-ink-3 text-body'>
                {kb.sources.length} source{kb.sources.length === 1 ? '' : 's'} · {documents} document
                {documents === 1 ? '' : 's'} ·{' '}
                {kb.lastRefreshedAt ? `indexed ${formatRelativeTime(kb.lastRefreshedAt)}` : 'never indexed'}
              </div>
            </div>
            <div className='flex shrink-0 items-center gap-2'>
              {settingsModal.trigger}
              {addContentModal.trigger}
            </div>
          </div>

          <IndexingPausedBanner
            envId={envId}
            kb={kb}
            modelLabel={embeddingModel ? `${providerLabel} · ${embeddingModel.modelName}` : null}
            onChangeModel={settingsModal.openSettings}
          />
          {failed > 0 && (
            <Callout tone='danger' icon={<Icons.alertCircle size={16} />}>
              {failed} document{failed === 1 ? '' : 's'} failed to index. Edit or remove the failing source, then
              reindex from Settings.
            </Callout>
          )}

          <KbSourcesTable envId={envId} kb={kb} />

          <button
            type='button'
            onClick={addContentModal.open}
            className='border-border-strong text-ink-3 hover:border-primary hover:bg-primary-softer flex items-center justify-center gap-2.5 rounded-card border-[1.5px] border-dashed p-[22px] text-body transition-colors'
          >
            <Icons.page size={20} className='text-ink-4' />
            {kb.sources.length === 0 ? 'No sources yet — drop PDFs, Markdown or text files here, or ' : 'Drop PDFs, Markdown or text files here, or '}
            <span className='text-primary'>paste URLs</span>
          </button>
        </div>

        {/* < lg: "Test retrieval" stacks below the sources. */}
        <aside className='border-border bg-surface-subtle flex shrink-0 flex-col gap-4 border-t p-6 lg:w-[380px] lg:border-t-0 lg:border-l'>
          <div className='flex flex-col gap-1'>
            <h3 className='text-ink text-stat font-semibold tracking-tight'>Test retrieval</h3>
            <p className='text-ink-4 text-xs leading-normal'>
              Shows which passages an agent would get for a question. No LLM is called.
            </p>
          </div>
          <div className='flex min-h-[360px] flex-1 flex-col'>
            <KbTestQueryPanel key={envId} envId={envId} indexed={kb.lastRefreshedAt != null} />
          </div>
          <div className='flex flex-col gap-2 text-meta'>
            <Eyebrow>Embedding</Eyebrow>
            <div className='flex justify-between gap-3'>
              <div className='text-ink-3'>Model</div>
              <div className={embeddingModel ? 'text-ink flex min-w-0 items-center gap-1.5' : 'text-ink-5'}>
                {embeddingModel && (
                  <ModelIcon model={embeddingModel.modelName} provider={embeddingModel.provider} size={14} variant='bare' />
                )}
                {embeddingModel ? (
                  <span className='truncate'>{`${providerLabel} · ${embeddingModel.modelName}`}</span>
                ) : kb.embeddingModelConfigId
                    ? 'Unknown model'
                    : 'Not set'}
              </div>
            </div>
            <div className='flex justify-between gap-3'>
              <div className='text-ink-3'>Dimensions</div>
              <div className={kb.embeddingDimension ? 'text-ink font-mono' : 'text-ink-5'}>
                {kb.embeddingDimension ?? 'Set on first index'}
              </div>
            </div>
            <div className='flex justify-between gap-3'>
              <div className='text-ink-3'>Last indexed</div>
              <div className={kb.lastRefreshedAt ? 'text-ink' : 'text-ink-5'}>
                {kb.lastRefreshedAt ? formatRelativeTime(kb.lastRefreshedAt) : 'Never'}
              </div>
            </div>
          </div>
        </aside>
      </div>
      {settingsModal.modal}
      {addContentModal.modal}
    </PageContainer>
  );
}
