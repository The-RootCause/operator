'use client';

import { DIALOG_STYLES, ModalTitle } from '@/features/platform/settings/components/modal-title';
import { Icons } from '@/components/icons';
import { useAppForm } from '@/lib/form';
import { modelConfigsQueryOptions } from '../../model-configs/api/queries';
import { useSaveKnowledgeBase } from '../api/mutations';
import { isStaleBaseError } from '../api/service';
import { knowledgeBaseFormSchema } from '../schemas/knowledge-base';
import { ReindexButton } from './reindex-button';
import { useLastReindexOutcome } from '../api/use-last-reindex';
import { useTestResultStore } from '../../model-configs/test-result-store';
import { formatRelativeTime } from '@/lib/utils';
import { useStore } from '@tanstack/react-form';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { knowledgeBaseKeys } from '../api/queries';
import { Alert, Button, InputNumber, Modal, Select } from 'antd';
import { agentModelOptionsQueryOptions } from '../../agents/api/queries';
import {
  buildRetrievalPayload,
  editsFromView,
  KEYWORD_LANGUAGES,
  retrievalEditsEqual,
  type KbRetrievalView,
  type RetrievalEdits
} from '../lib/retrieval-settings';
import { providersQueryOptions } from '../../model-configs/api/queries';
import * as React from 'react';
import { toast } from 'sonner';
import type { KnowledgeBaseDetail } from '@/types/platform';
import { ModelIcon } from '@/components/icons/model-icon';


/** Deep-equal enough for this form's chunking-config JSON — parsed-object comparison, key order doesn't matter. */
function chunkingConfigsEqual(a: string, b: string): boolean {
  try {
    return JSON.stringify(JSON.parse(a)) === JSON.stringify(JSON.parse(b));
  } catch {
    return a === b;
  }
}

/**
 * The environment's one knowledge base's "Settings" — the embedding-model picker (+ dimension
 * display) and reindex/force-refresh action, behind a settings button. A bounded, scoped edit of
 * one entity's config fits a Modal, not a Drawer or a full page.
 *
 * There's no "create" mode: this component only edits an existing KB. An environment without one
 * shows the workspace's empty state instead, whose explicit "Create knowledge base" action
 * (`useCreateEnvironmentKnowledgeBase`, `POST .../knowledge-bases`) creates it. Re-embed
 * confirmation: saving a change to `embeddingModelConfigId` (the
 * only field exposed here — chunking config is deliberately hidden, see the
 * commented-out block below) triggers a real, synchronous re-embed of every source, so a
 * `Modal.confirm` gate warns about it before submitting rather than surprising the user with a
 * slow save.
 */
function KnowledgeBaseSettingsModal({
  envId,
  projectId,
  kb,
  open,
  onClose
}: {
  envId: string;
  projectId: string;
  kb: KnowledgeBaseDetail;
  open: boolean;
  onClose: () => void;
}) {
  const { data: modelConfigs } = useQuery(modelConfigsQueryOptions(projectId));
  const { data: providers } = useQuery(providersQueryOptions());
  const { data: chatModels } = useQuery(agentModelOptionsQueryOptions(projectId));
  // Retrieval settings (docs/retrieval.md) live outside the TanStack form: they never trigger a
  // re-embed, and are only sent when changed (merged into the stored object, see buildRetrievalPayload).
  const retrievalView = (kb.retrieval ?? null) as KbRetrievalView | null;
  const [initialRetrieval] = React.useState<RetrievalEdits>(() => editsFromView(retrievalView));
  const [retrieval, setRetrieval] = React.useState<RetrievalEdits>(initialRetrieval);
  const patchRetrieval = (patch: Partial<RetrievalEdits>) => setRetrieval((r) => ({ ...r, ...patch }));
  const hybridSupported = retrievalView?.hybridSupported !== false;
  const usesRerankerConnection = Boolean(retrievalView?.rerankerId);
  const providerName = (id: string) => providers?.find((p) => p.id === id)?.label ?? id;
  const saveKb = useSaveKnowledgeBase(envId, kb.id);
  const queryClient = useQueryClient();
  // Session-only signals (no persisted health/last-error on the backend): the Models page's last
  // "Test connection" result per model config, and this KB's last re-index outcome.
  const testResults = useTestResultStore((st) => st.results);
  const lastReindex = useLastReindexOutcome(envId, kb.id);

  // Captured once at mount — this component remounts fresh per KB revision via the `key` at the
  // call site whenever the modal reopens, so this always reflects what's currently saved.
  const initialValuesRef = React.useRef({
    embeddingModelConfigId: kb.embeddingModelConfigId ?? '',
    chunkingConfigText: JSON.stringify(kb.chunkingConfig ?? {}, null, 2)
  });

  async function doSave(value: { embeddingModelConfigId: string; chunkingConfigText: string }, willReindex: boolean) {
    const chunkingConfig = JSON.parse(value.chunkingConfigText) as Record<string, unknown>;
    const embeddingModelConfigId = value.embeddingModelConfigId || null;
    const sourceCount = kb.sources.length;
    const retrievalChanged = !retrievalEditsEqual(retrieval, initialRetrieval);
    await saveKb.mutateAsync(
      // `sourceBlobSha`, not `sourceCommitSha` — the backend's stale-base check compares blob
      // shas, not commit shas (see `types/platform.ts`'s `KnowledgeBaseDetail.sourceBlobSha` doc
      // comment; sending `sourceCommitSha` here would 409 with STALE_BASE unconditionally).
      {
        embeddingModelConfigId,
        chunkingConfig,
        baseCommitSha: kb.sourceBlobSha,
        ...(retrievalChanged ? { retrieval: buildRetrievalPayload(retrievalView?.config, retrieval) } : {})
      },
      {
        onSuccess: () => {
          if (willReindex) {
            toast.success(`Settings updated — re-embedding ${sourceCount} source${sourceCount === 1 ? '' : 's'} now.`);
          } else {
            toast.success('Knowledge base settings updated');
          }
          onClose();
        },
        onError: (error) => {
          if (isStaleBaseError(error)) {
            // Storage-neutral copy (gitless or repo-backed alike), and the cached KB is
            // refetched so "reopen" really does load the latest version instead of the same stale one.
            void queryClient.invalidateQueries({ queryKey: knowledgeBaseKeys.env(envId) });
            toast.error('Someone else changed these settings while you were editing, so your save was blocked. Reopen settings to load the latest version.');
            return;
          }
          toast.error("Couldn't save settings. Try again.");
        }
      }
    );
  }

  const form = useAppForm({
    defaultValues: {
      embeddingModelConfigId: kb.embeddingModelConfigId ?? '',
      chunkingConfigText: JSON.stringify(kb.chunkingConfig ?? {}, null, 2)
    },
    validators: { onSubmit: knowledgeBaseFormSchema },
    onSubmit: async ({ value }) => {
      const initial = initialValuesRef.current;
      const modelChanged = value.embeddingModelConfigId !== initial.embeddingModelConfigId;
      const chunkingChanged = !chunkingConfigsEqual(value.chunkingConfigText, initial.chunkingConfigText);
      const willReindex = modelChanged || chunkingChanged;

      if (willReindex) {
        const sourceCount = kb.sources.length;
        Modal.confirm({
          title: 'This will re-embed your knowledge base',
          content: modelChanged
            ? `Changing the embedding model will re-embed all ${sourceCount} source${sourceCount === 1 ? '' : 's'} — this rebuilds the vector table and may take a moment.`
            : `Changing the chunking config will re-embed all ${sourceCount} source${sourceCount === 1 ? '' : 's'} — this may take a moment.`,
          okText: 'Save and re-embed',
          cancelText: 'Cancel',
          onOk: () => doSave(value, true)
        });
        return;
      }

      await doSave(value, false);
    }
  });

  const modelOptions = [
    { value: '', label: 'No embedding model (retrieval disabled)' },
    ...(modelConfigs ?? []).map((mc) => ({ value: mc.id, label: `${mc.modelName} · ${providerName(mc.provider)}` }))
  ];
  const currentModelConfigId = useStore(form.store, (s) => s.values.embeddingModelConfigId);
  const currentModel = modelConfigs?.find((mc) => mc.id === currentModelConfigId);
  const isSaving = saveKb.isPending;

  return (
    <Modal
      styles={DIALOG_STYLES}
      title={
        <ModalTitle
          icon={<Icons.settings size={22} />}
          title='Knowledge base settings'
          description={`${kb.slug} · ${kb.sources.length} source${kb.sources.length === 1 ? '' : 's'}`}
        />
      }
      open={open}
      onCancel={onClose}
      destroyOnHidden
      width={500}
      footer={
        <div className='flex justify-end gap-2'>
          <Button className='rounded-button' onClick={onClose}>Cancel</Button>
          <Button className='rounded-button' type='primary' loading={isSaving} htmlType='submit' form='knowledge-base-settings-modal'>
            Save
          </Button>
        </div>
      }
    >
      {isSaving && (
        <Alert
          type='info'
          showIcon
          className='mb-4'
          message='Saving…'
          description='If the embedding model changed, this also re-embeds sources — it may take a moment.'
        />
      )}
      <form
        id='knowledge-base-settings-modal'
        className='flex flex-col gap-3.5'
        onSubmit={(e) => {
          e.preventDefault();
          form.handleSubmit();
        }}
      >
        <form.AppField
          name='embeddingModelConfigId'
          children={(field) => (
            <div className='flex flex-col gap-1.5'>
              <label htmlFor='kb-embedding-model' className='text-ink text-body font-medium'>
                Embedding model
              </label>
              <Select
                id='kb-embedding-model'
                value={field.state.value}
                onChange={(v) => field.handleChange(v)}
                options={modelOptions}
                className='h-[42px] text-sm'
                suffixIcon={<Icons.chevronsUpDown size={18} className='text-ink-4' />}
                labelRender={({ value }) => {
                  const mc = modelConfigs?.find((m) => m.id === value);
                  if (!mc) return <span className='text-ink-4'>No embedding model (retrieval disabled)</span>;
                  const tested = testResults[mc.id]?.result;
                  return (
                    <span className='flex items-center gap-2.5'>
                      <ModelIcon model={mc.modelName} provider={mc.provider} size={22} />
                      <span className='text-ink min-w-0 flex-1 truncate'>
                        {mc.modelName} <span className='text-ink-4 text-meta'>· {providerName(mc.provider)}</span>
                      </span>
                      {tested && !tested.success && (
                        <span className='text-warning flex items-center gap-1 text-xs' title={tested.message}>
                          <Icons.warning size={14} />
                          Unreachable
                        </span>
                      )}
                      {tested?.success && (
                        <span className='text-success flex items-center gap-1 text-xs'>
                          <Icons.circleCheck size={14} />
                          Reachable
                        </span>
                      )}
                    </span>
                  );
                }}
              />
              <div className='text-ink-4 text-xs leading-normal'>
                {currentModel
                  ? `Changing it re-embeds every source. ${kb.embeddingDimension ? `${kb.embeddingDimension} dimensions today.` : 'Dimensions are set on the first index.'}`
                  : currentModelConfigId
                    ? 'Dimensions are set on the next index.'
                    : 'No embedding model selected — retrieval and the test-query tool are disabled.'}
              </div>
            </div>
          )}
        />
        <div className='border-border flex flex-col gap-3 rounded-input border p-3'>
          <div className='flex items-center gap-2'>
            <Icons.search size={18} className='text-ink-4 shrink-0' />
            <span className='text-ink text-body font-medium'>Retrieval</span>
          </div>
          <div className='grid grid-cols-1 gap-3 sm:grid-cols-2'>
            <div className='flex min-w-0 flex-col gap-1.5'>
              <label htmlFor='kb-retrieval-mode' className='text-ink text-meta font-medium'>
                Search mode
              </label>
              <Select
                id='kb-retrieval-mode'
                value={retrieval.mode}
                onChange={(mode) => patchRetrieval({ mode })}
                options={[
                  { value: 'vector', label: 'Vector (semantic)' },
                  {
                    value: 'hybrid',
                    label: 'Hybrid (keyword + vector)',
                    disabled: !hybridSupported && retrieval.mode !== 'hybrid'
                  }
                ]}
                suffixIcon={<Icons.chevronsUpDown size={18} className='text-ink-4' />}
              />
            </div>
            {retrieval.mode === 'hybrid' && (
              <div className='flex min-w-0 flex-col gap-1.5'>
                <label htmlFor='kb-keyword-language' className='text-ink text-meta font-medium'>
                  Keyword language
                </label>
                <Select
                  id='kb-keyword-language'
                  showSearch
                  value={retrieval.keywordLanguage}
                  onChange={(keywordLanguage) => patchRetrieval({ keywordLanguage })}
                  options={KEYWORD_LANGUAGES}
                  suffixIcon={<Icons.chevronsUpDown size={18} className='text-ink-4' />}
                />
              </div>
            )}
            <div className='flex min-w-0 flex-col gap-1.5'>
              <label htmlFor='kb-min-relevance' className='text-ink text-meta font-medium'>
                Minimum relevance
              </label>
              <InputNumber
                id='kb-min-relevance'
                className='w-full'
                min={0}
                max={1}
                step={0.05}
                placeholder='Off'
                value={retrieval.minRelevance}
                onChange={(v) => patchRetrieval({ minRelevance: typeof v === 'number' ? v : null })}
              />
            </div>
            <div className='flex min-w-0 flex-col gap-1.5'>
              <label htmlFor='kb-weak-hit' className='text-ink text-meta font-medium'>
                Weak-match threshold
              </label>
              <InputNumber
                id='kb-weak-hit'
                className='w-full'
                min={0}
                max={1}
                step={0.05}
                placeholder='0.5 (default)'
                value={retrieval.weakHitThreshold}
                onChange={(v) => patchRetrieval({ weakHitThreshold: typeof v === 'number' ? v : null })}
              />
            </div>
            <div className='flex min-w-0 flex-col gap-1.5'>
              <label htmlFor='kb-llm-rerank' className='text-ink text-meta font-medium'>
                LLM re-ranking
              </label>
              <Select
                id='kb-llm-rerank'
                value={retrieval.llmRerankModelConfigId ?? ''}
                disabled={usesRerankerConnection}
                onChange={(v: string) => patchRetrieval({ llmRerankModelConfigId: v || null })}
                options={[
                  { value: '', label: 'Off' },
                  ...(chatModels ?? []).map((mc) => ({ value: mc.id, label: `${mc.modelName} · ${providerName(mc.provider)}` }))
                ]}
                suffixIcon={<Icons.chevronsUpDown size={18} className='text-ink-4' />}
              />
            </div>
          </div>
          <div className='text-ink-4 text-xs leading-normal'>
            {retrieval.mode === 'hybrid' && !hybridSupported
              ? 'Hybrid search needs a Postgres vector store; this knowledge base’s store runs vector-only. '
              : retrieval.mode === 'hybrid'
                ? 'Hybrid adds full-text keyword matches (exact terms, codes, names) and fuses both rankings. '
                : ''}
            Minimum relevance (0–1) drops chunks scoring below it before ranking; leave empty for no floor. A
            retrieval whose best match scores below the weak-match threshold is flagged “weak match” in traces and
            transcripts.
            {usesRerankerConnection
              ? ' A reranker connection is attached, so LLM re-ranking is unavailable.'
              : ' LLM re-ranking asks a chat model to order the candidates (one extra call per retrieval).'}
          </div>
        </div>
        {/*
          `chunkingConfigText` is intentionally not rendered here — the raw
          JSON textarea isn't wanted in this UI. The field itself, its default (`'{}'`), and the
          re-embed-on-change detection (`chunkingConfigsEqual` above) all stay wired exactly as
          before with a sensible default — since nothing in the UI can change it anymore, that
          comparison is now effectively always "unchanged", and `embeddingModelConfigId` alone
          drives the re-embed confirmation in practice. Not deleted from the form/mutation
          payload: the backend still expects `chunkingConfig` on every save.
        */}
        <div className='border-border flex items-center gap-2.5 rounded-input border p-3'>
          <Icons.refresh size={20} className='text-ink-4 shrink-0' />
          <div className='flex min-w-0 flex-1 flex-col gap-0.5'>
            <div className='text-ink text-body font-medium'>Re-index all sources</div>
            {lastReindex?.failed ? (
              <div className='text-danger text-xs'>
                Last attempt failed {formatRelativeTime(new Date(lastReindex.at).toISOString())}
                {lastReindex.message ? `: ${lastReindex.message}` : ''}
              </div>
            ) : (
              <div className='text-ink-4 text-xs'>
                {kb.lastRefreshedAt ? `Last indexed ${formatRelativeTime(kb.lastRefreshedAt)}` : 'Never indexed'}
              </div>
            )}
          </div>
          <ReindexButton envId={envId} kb={kb} />
        </div>
      </form>
    </Modal>
  );
}

export function useKnowledgeBaseSettingsModal({
  envId,
  projectId,
  kb
}: {
  envId: string;
  projectId: string;
  kb: KnowledgeBaseDetail;
}) {
  const [open, setOpen] = React.useState(false);

  return {
    openSettings: () => setOpen(true),
    trigger: (
      <Button className='rounded-button' icon={<Icons.adjustments size={17} />} onClick={() => setOpen(true)}>
        Settings
      </Button>
    ),
    modal: open && (
      <KnowledgeBaseSettingsModal
        key={kb.sourceCommitSha ?? kb.id}
        envId={envId}
        projectId={projectId}
        kb={kb}
        open={open}
        onClose={() => setOpen(false)}
      />
    )
  };
}
