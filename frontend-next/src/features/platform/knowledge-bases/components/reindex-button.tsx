'use client';

import { cn } from '@/lib/utils';
import { Button } from 'antd';
import { toast } from 'sonner';
import { useReindexKnowledgeBase } from '../api/mutations';
import { summarizeReindexError } from '../api/use-last-reindex';

/**
 * Triggers `KnowledgeIngestionService`'s real (synchronous) reindex — genuinely re-fetches every
 * source and re-embeds it, unlike the old simulated "queues a reindex, no worker ever picks it up"
 * behavior this button used to describe. The toast reports the real per-source outcome instead of
 * a generic "queued" message. Takes a bare `{id, slug}` (not the old `KnowledgeBaseSummary`) so it
 * works against the single-KB `KnowledgeBaseDetail` shape the workspace page now reads — this KB
 * has no separate display `name`, only `slug`.
 */
export function ReindexButton({
  envId,
  kb,
  label = 'Re-index',
  className
}: {
  envId: string;
  kb: { id: string; slug: string };
  label?: string;
  className?: string;
}) {
  const reindex = useReindexKnowledgeBase(envId, kb.id);

  return (
    <Button
      size='small'
      className={cn('rounded-button h-8 px-3 text-meta font-medium', className)}
      loading={reindex.isPending}
      title='Re-fetches every source and re-embeds it — runs synchronously, may take a few seconds'
      onClick={() =>
        reindex.mutate(undefined, {
          onSuccess: (result) => {
            if (result.status === 'skipped') {
              toast.warning(`"${kb.slug}" skipped: ${summarizeReindexError(result.errors[0]) ?? 'nothing to reindex'}`);
              return;
            }
            if (result.sourcesFailed > 0) {
              toast.warning(`"${kb.slug}": ${result.sourcesProcessed} refreshed, ${result.sourcesFailed} failed`);
              return;
            }
            toast.success(`"${kb.slug}" refreshed — ${result.sourcesProcessed} source(s) re-embedded.`);
          },
          onError: () => toast.error("Couldn't refresh knowledge base. Try again.")
        })
      }
    >
      {label}
    </Button>
  );
}
