'use client';

import Link from 'next/link';
import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { toast } from 'sonner';
import { Alert, Button, InputNumber, Skeleton, Switch } from 'antd';
import { Icons } from '@/components/icons';
import type { KbRetrievalView } from '@/features/platform/knowledge-bases/lib/retrieval-settings';
import { cn } from '@/lib/utils';
import { environmentKnowledgeBaseQueryOptions } from '@/features/platform/knowledge-bases/api/queries';
import { PanelCard, relativeTime } from './list-primitives';
import {
  agentKnowledgeBaseLinkCandidatesQueryOptions,
  agentKnowledgeBaseLinksQueryOptions
} from '../api/queries';
import { useReplaceAgentKnowledgeBaseLinks } from '../api/mutations';
import {
  compactRetrievalOverride,
  type KbRetrievalOverride,
  type KnowledgeBaseLinkSummary,
  type KnowledgeBaseLinkWriteRequest
} from '../api/service';

/**
 * "Knowledge" card in the agent editor's right column — per-agent knowledge-base / RAG
 * access, backed by `AgentKnowledgeBaseLinkController` (the only real write path for
 * `agent_knowledge_base_links`; an agent's `knowledgeBaseRefs` only ever reached `agent.yaml`).
 *
 * One row per knowledge base in the environment (linked ∪ candidates) with a `Switch`; flipping it
 * fires the real full-replace call immediately, always sent as "everything currently on" with
 * `retrievalConfig: null`. Retrieval is always over the whole KB — `retrieval_config` has no defined
 * schema for per-article scoping on the backend yet, so the old disabled "Specific articles" control
 * was dropped in the redesign in favour of a plain "All articles" note + a link to manage sources.
 * The status line ("2 sources · waiting to index") is composed from the environment's knowledge
 * base detail (`GET .../knowledge-base`: `sources.length` + `lastRefreshedAt`) — the link summary
 * itself carries only `id`/`slug`. Falls back to the on/off note while that loads.
 *
 * An enabled row's "Retrieval" disclosure edits this agent's override for that KB (top-k, minimum
 * relevance and weak-match threshold; empty = inherit the KB's setting — docs/retrieval.md). The PUT is a full
 * replace, so every write re-sends each link's current override (toggling a KB used to wipe them).
 */
export function KbAccessSection({
  orgId,
  projectId,
  envId,
  agentId
}: {
  orgId: string;
  projectId: string;
  envId: string;
  agentId: string;
}) {
  const linkedQuery = useQuery(agentKnowledgeBaseLinksQueryOptions(envId, agentId));
  const candidatesQuery = useQuery(agentKnowledgeBaseLinkCandidatesQueryOptions(envId, agentId));
  const replaceLinks = useReplaceAgentKnowledgeBaseLinks(envId, agentId);
  const kbDetailQuery = useQuery({ ...environmentKnowledgeBaseQueryOptions(envId), retry: false });

  const linked = linkedQuery.data ?? [];
  const candidates = candidatesQuery.data ?? [];
  // Union of both, de-duplicated by id — every knowledge base in the environment gets one row.
  const allKbs = new Map<string, KnowledgeBaseLinkSummary>();
  [...linked, ...candidates].forEach((kb) => allKbs.set(kb.id, kb));
  const rows = [...allKbs.values()];
  const kbManagementHref = `/orgs/${orgId}/projects/${projectId}/env/${envId}/knowledge-bases`;

  function linkRequests(ids: string[], overrides: Record<string, KbRetrievalOverride | null> = {}): KnowledgeBaseLinkWriteRequest[] {
    return ids.map((id) => ({
      knowledgeBaseId: id,
      retrievalConfig: null,
      retrievalOverride: id in overrides ? overrides[id] : compactRetrievalOverride(linked.find((l) => l.id === id)?.retrievalOverride)
    }));
  }

  function saveOverride(kb: KnowledgeBaseLinkSummary, override: KbRetrievalOverride | null) {
    replaceLinks.mutate(linkRequests(linked.map((l) => l.id), { [kb.id]: compactRetrievalOverride(override) }), {
      onSuccess: () => toast.success(`Retrieval settings for ${kb.slug} saved`),
      onError: () => toast.error("Couldn't save the retrieval settings. Check the values and try again.")
    });
  }

  function handleToggle(kb: KnowledgeBaseLinkSummary, checked: boolean) {
    const nextLinkedIds = checked
      ? [...new Set([...linked.map((l) => l.id), kb.id])]
      : linked.filter((l) => l.id !== kb.id).map((l) => l.id);
    const links = linkRequests(nextLinkedIds);
    // Saves immediately (agent_knowledge_base_links is plain Postgres, not part of the git-backed
    // agent definition) — confirmed with a toast so it's obvious nothing waits for Save.
    replaceLinks.mutate(links, {
      onSuccess: () => toast.success(checked ? `Retrieval from ${kb.slug} on` : `Retrieval from ${kb.slug} off`),
      onError: () => toast.error("Couldn't update knowledge access. Try again.")
    });
  }

  return (
    <PanelCard
      title='Knowledge'
      flush
    >
      {linkedQuery.isError || candidatesQuery.isError ? (
        <div className='p-5'>
          <Alert type='error' showIcon message="Couldn't load this agent's knowledge bases." />
        </div>
      ) : linkedQuery.isLoading || candidatesQuery.isLoading ? (
        <div className='p-5'>
          <Skeleton active paragraph={{ rows: 1 }} title={false} />
        </div>
      ) : rows.length === 0 ? (
        <p className='text-ink-4 px-5 py-4 text-body'>
          No knowledge base in this environment yet.{' '}
          <Link href={kbManagementHref} className='text-primary hover:underline'>
            Create one
          </Link>
          .
        </p>
      ) : (
        <ul className='divide-surface-sunken divide-y'>
          {rows.map((kb) => {
            const enabled = linked.some((l) => l.id === kb.id);
            const detail = kbDetailQuery.data?.id === kb.id ? kbDetailQuery.data : undefined;
            const indexed = detail ? relativeTime(detail.lastRefreshedAt) : null;
            const linkedKb = linked.find((l) => l.id === kb.id);
            return (
              <li key={kb.id} className='flex flex-col gap-2 px-5 py-3.5'>
                <div className='flex items-center justify-between gap-3'>
                <div className='flex min-w-0 flex-1 flex-col gap-0.5'>
                  <div className='text-ink truncate text-body font-medium'>{kb.slug}</div>
                  {detail ? (
                    <div className={cn('text-xs', indexed ? 'text-ink-4' : 'text-warning')}>
                      {detail.sources.length} {detail.sources.length === 1 ? 'source' : 'sources'} ·{' '}
                      {indexed ? `indexed ${indexed}` : 'waiting to index'}
                    </div>
                  ) : (
                    <div className='text-ink-4 text-xs'>
                      {enabled ? 'Retrieves from all articles' : 'Not used by this agent'}
                    </div>
                  )}
                </div>
                <Switch
                  checked={enabled}
                  loading={replaceLinks.isPending}
                  onChange={(checked) => handleToggle(kb, checked)}
                  aria-label={`Enable retrieval from ${kb.slug} for this agent`}
                />
                </div>
                {enabled && linkedKb && (
                  <RetrievalOverrideEditor
                    key={JSON.stringify(linkedKb.retrievalOverride ?? null)}
                    kbId={kb.id}
                    kbSlug={kb.slug}
                    override={linkedKb.retrievalOverride ?? null}
                    kbRetrieval={(detail?.retrieval ?? null) as KbRetrievalView | null}
                    saving={replaceLinks.isPending}
                    onSave={(o) => saveOverride(kb, o)}
                  />
                )}
              </li>
            );
          })}
        </ul>
      )}
    </PanelCard>
  );
}

/** Per-agent top-k / minimum-relevance override for one linked KB; empty fields inherit the KB. */
function RetrievalOverrideEditor({
  kbId,
  kbSlug,
  override,
  kbRetrieval,
  saving,
  onSave
}: {
  kbId: string;
  kbSlug: string;
  override: KbRetrievalOverride | null;
  kbRetrieval: KbRetrievalView | null;
  saving: boolean;
  onSave: (override: KbRetrievalOverride | null) => void;
}) {
  const [open, setOpen] = useState(false);
  const [topK, setTopK] = useState<number | null>(override?.topK ?? null);
  const [minRelevance, setMinRelevance] = useState<number | null>(override?.minRelevance ?? null);
  const [weakHitThreshold, setWeakHitThreshold] = useState<number | null>(override?.weakHitThreshold ?? null);
  const dirty =
    topK !== (override?.topK ?? null) ||
    minRelevance !== (override?.minRelevance ?? null) ||
    weakHitThreshold !== (override?.weakHitThreshold ?? null);
  const overridden = override?.topK != null || override?.minRelevance != null || override?.weakHitThreshold != null;
  return (
    <div className='flex flex-col gap-2'>
      <button
        type='button'
        onClick={() => setOpen((o) => !o)}
        aria-expanded={open}
        className='text-ink-4 hover:text-ink flex items-center gap-1 self-start text-xs'
      >
        {open ? <Icons.chevronDown size={12} /> : <Icons.chevronRight size={12} />}
        Retrieval{overridden ? ' · customised for this agent' : ' · knowledge base defaults'}
      </button>
      {open && (
        <div className='bg-surface-subtle flex flex-wrap items-end gap-3 rounded-input p-3'>
          <div className='flex min-w-[110px] flex-1 flex-col gap-1 text-xs'>
            <label htmlFor={`kb-topk-${kbId}`} className='text-ink-3'>
              Top-k
            </label>
            <InputNumber
              id={`kb-topk-${kbId}`}
              size='small'
              className='w-full'
              min={1}
              max={200}
              precision={0}
              placeholder={kbRetrieval?.topK != null ? `${kbRetrieval.topK} (KB)` : 'KB default'}
              value={topK}
              onChange={(v) => setTopK(typeof v === 'number' ? v : null)}
              aria-label={`Top-k for ${kbSlug}`}
            />
          </div>
          <div className='flex min-w-[110px] flex-1 flex-col gap-1 text-xs'>
            <label htmlFor={`kb-min-relevance-${kbId}`} className='text-ink-3'>
              Min relevance
            </label>
            <InputNumber
              id={`kb-min-relevance-${kbId}`}
              size='small'
              className='w-full'
              min={0}
              max={1}
              step={0.05}
              placeholder={kbRetrieval?.minRelevance != null ? `${kbRetrieval.minRelevance} (KB)` : 'Off'}
              value={minRelevance}
              onChange={(v) => setMinRelevance(typeof v === 'number' ? v : null)}
              aria-label={`Minimum relevance for ${kbSlug}`}
            />
          </div>
          <div className='flex min-w-[110px] flex-1 flex-col gap-1 text-xs'>
            <label htmlFor={`kb-weak-hit-${kbId}`} className='text-ink-3'>
              Weak match below
            </label>
            <InputNumber
              id={`kb-weak-hit-${kbId}`}
              size='small'
              className='w-full'
              min={0}
              max={1}
              step={0.05}
              placeholder={kbRetrieval?.weakHitThreshold != null ? `${kbRetrieval.weakHitThreshold} (KB)` : '0.5 (KB)'}
              value={weakHitThreshold}
              onChange={(v) => setWeakHitThreshold(typeof v === 'number' ? v : null)}
              aria-label={`Weak-match threshold for ${kbSlug}`}
            />
          </div>
          <Button
            size='small'
            type='primary'
            className='rounded-button'
            disabled={!dirty}
            loading={saving && dirty}
            onClick={() =>
              onSave({
                ...override,
                topK: topK ?? undefined,
                minRelevance: minRelevance ?? undefined,
                weakHitThreshold: weakHitThreshold ?? undefined
              })
            }
          >
            Save
          </Button>
        </div>
      )}
    </div>
  );
}
