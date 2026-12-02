'use client';

import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import type { KbSourceBatchItemResult } from '@/types/platform';
import * as React from 'react';
import { toast } from 'sonner';
import { useBatchCreateKbSources } from '../api/mutations';
import { parseBatchUrls } from '../schemas/kb-source';

/** `https://httpbin.org/html` → `httpbin.org/html` — the short form the design's per-URL list uses. */
export function shortUrl(uri: string): string {
  try {
    const u = new URL(uri);
    return `${u.host}${u.pathname === '/' ? '' : u.pathname}${u.search}`;
  } catch {
    return uri;
  }
}

/**
 * State + submit for the "URLs" tab of `kb-add-content-modal.tsx` — a "one URL per line" textarea
 * with live line-level validation (`parseBatchUrls`), submitted via `POST .../sources/batch` (see
 * `api/service.ts`'s `batchCreateKbSources`). Lifted into a hook so the modal's shared footer
 * (Cancel · "Add N sources") can own the submit button; the per-URL report stays
 * visible after submit so failed URLs can be fixed and resubmitted without the modal closing.
 */
export function useKbSourceBatch(envId: string, kbId: string) {
  const [text, setText] = React.useState('');
  const [results, setResults] = React.useState<KbSourceBatchItemResult[] | null>(null);
  const batchCreate = useBatchCreateKbSources(envId, kbId);
  const parsed = parseBatchUrls(text);

  function submit() {
    if (parsed.valid.length === 0) return;
    batchCreate.mutate(parsed.valid, {
      onSuccess: (result) => {
        setResults(result.results);
        if (result.failed === 0) {
          toast.success(`${result.succeeded} source${result.succeeded === 1 ? '' : 's'} added`);
        } else {
          toast.warning(`${result.succeeded} added, ${result.failed} failed — see details below`);
        }
      },
      onError: () => toast.error("Couldn't add URLs. Try again.")
    });
  }

  function reset() {
    setResults(null);
    setText('');
  }

  return { text, setText, parsed, results, submit, reset, isPending: batchCreate.isPending };
}

type Batch = ReturnType<typeof useKbSourceBatch>;

function StatusRow({ ok, children }: { ok: boolean; children: React.ReactNode }) {
  return (
    <div className='flex items-start gap-2'>
      {ok ? (
        <Icons.circleCheck size={16} className='text-success mt-px shrink-0' />
      ) : (
        <Icons.xCircle size={16} className='text-danger mt-px shrink-0' />
      )}
      <div className='min-w-0 break-all'>{children}</div>
    </div>
  );
}

/** "Add sources" body for the URLs tab: mono textarea, then one status line per URL. */
export function KbUrlSourcesPane({ batch }: { batch: Batch }) {
  const { text, setText, parsed, results } = batch;
  const lines = text.split('\n');

  return (
    <div className='flex flex-col gap-3.5'>
      <textarea
        aria-label='URLs, one per line'
        className={cn(
          'border-border-strong text-ink placeholder:text-ink-5 focus:border-primary focus:ring-focus-ring min-h-[90px] w-full resize-y rounded-input border bg-card p-3 font-mono text-meta leading-[1.8] outline-none focus:ring-3',
          results && 'bg-surface-subtle'
        )}
        rows={3}
        placeholder={'https://example.com/\nhttps://example.com/faq'}
        value={text}
        readOnly={results !== null}
        onChange={(e) => setText(e.target.value)}
      />
      {results ? (
        <div className='flex flex-col gap-1.5 text-meta'>
          {results.map((r, i) => (
            <StatusRow key={`${r.uri}-${i}`} ok={r.success}>
              {shortUrl(r.uri)} · {r.success ? 'added' : <span className='text-danger-text'>{r.error ?? 'failed'}</span>}
            </StatusRow>
          ))}
        </div>
      ) : parsed.totalNonEmptyLines > 0 ? (
        <div className='flex flex-col gap-1.5 text-meta'>
          {parsed.valid.map((uri) => (
            <StatusRow key={uri} ok>
              {shortUrl(uri)} · ready to add
            </StatusRow>
          ))}
          {parsed.invalidLineNumbers.map((n) => (
            <StatusRow key={`bad-${n}`} ok={false}>
              <span className='font-mono'>{lines[n - 1]?.trim()}</span> ·{' '}
              <span className='text-danger-text'>line {n} isn&apos;t an http(s) URL</span>
            </StatusRow>
          ))}
        </div>
      ) : (
        <div className='text-ink-4 text-xs'>Paste one URL per line. Each page is fetched at index time.</div>
      )}
    </div>
  );
}
