'use client';

import { Icons } from '@/components/icons';
import { STATUS_COLORS } from '@/components/platform/status-colors';
import type { EnvKbTestQueryMatch, EnvKbTestQueryResult } from '@/types/platform';
import { Button, Tag, Typography } from 'antd';
import * as React from 'react';
import { useTestQueryEnvironmentKnowledgeBases } from '../api/mutations';
import { anyReranked, relevanceDetails, weakKnowledgeBases } from '../lib/test-query-display';

const { Paragraph } = Typography;

/**
 * The environment test-query now runs the chat turn's own retrieval pipeline, reranker
 * included — each match carries `rerankScore` (null when its KB has no reranker) and each group the
 * `rerankerId` that applied. Hand-typed extension until `src/types/platform.ts` picks the fields up.
 */
type RerankedMatch = EnvKbTestQueryMatch & { rerankScore?: number | null };

function isReranked(result: EnvKbTestQueryResult | undefined): boolean {
  return !!result && anyReranked(result.byKnowledgeBase);
}

type Turn = {
  id: string;
  query: string;
  status: 'loading' | 'done' | 'error';
  result?: EnvKbTestQueryResult;
  errorMessage?: string;
};

function scoreTone(score: number | null): keyof typeof STATUS_COLORS {
  if (score === null) return 'neutral';
  if (score >= 0.75) return 'good';
  if (score >= 0.5) return 'attention';
  return 'neutral';
}

/**
 * Flattens a `EnvKbTestQueryResult` into one score-ordered card list for display. Prefers the
 * backend's own `combinedRanking` when it's populated (only when every KB that matched shares one
 * embedding model, so scores are genuinely comparable) — otherwise falls back to concatenating
 * `byKnowledgeBase`'s per-KB matches (each already came back in that KB's own relevance order) so
 * the UI still reads as one merged list, just without a single global sort guarantee across KBs
 * using different embedding models.
 */
function flattenMatches(result: EnvKbTestQueryResult): EnvKbTestQueryMatch[] {
  if (result.scoresComparableAcrossKnowledgeBases && result.combinedRanking.length > 0) {
    return result.combinedRanking;
  }
  return result.byKnowledgeBase.flatMap((group) => group.matches);
}

/** Per-KB `error` entries (e.g. a KB's embedding provider was unreachable) — surfaced, not silently dropped. */
function groupErrors(result: EnvKbTestQueryResult): { knowledgeBaseSlug: string; error: string }[] {
  return result.byKnowledgeBase
    .filter((g): g is typeof g & { error: string } => Boolean(g.error))
    .map((g) => ({ knowledgeBaseSlug: g.knowledgeBaseSlug, error: g.error }));
}

/**
 * The actual chat transcript + input. A separate component from `KbTestQueryModal` so it can be
 * mounted fresh per modal-open (`key={envId}` at the call site) without an effect-based reset —
 * same rationale as the per-KB version this replaced.
 */
function KbTestQueryPanel({ envId, indexed = true }: { envId: string; indexed?: boolean }) {
  const [input, setInput] = React.useState('');
  const [turns, setTurns] = React.useState<Turn[]>([]);
  const testQuery = useTestQueryEnvironmentKnowledgeBases(envId);
  const scrollRef = React.useRef<HTMLDivElement>(null);

  React.useEffect(() => {
    scrollRef.current?.scrollTo({ top: scrollRef.current.scrollHeight, behavior: 'smooth' });
  }, [turns]);

  function handleSend() {
    const query = input.trim();
    if (!query) return;
    const id = `${Date.now()}`;
    setTurns((prev) => [...prev, { id, query, status: 'loading' }]);
    setInput('');
    testQuery.mutate(
      // No maxResults: each KB answers with its own effective retrieval topK, exactly as a chat turn
      // retrieves (a hardcoded 8 here returned more matches than topK=5).
      { query },
      {
        onSuccess: (result) => {
          setTurns((prev) => prev.map((t) => (t.id === id ? { ...t, status: 'done', result } : t)));
        },
        onError: (error) => {
          const message = error instanceof Error ? error.message : "Couldn't run this test query.";
          setTurns((prev) =>
            prev.map((t) => (t.id === id ? { ...t, status: 'error', errorMessage: message } : t))
          );
        }
      }
    );
  }

  return (
    <div className='flex min-h-0 flex-1 flex-col gap-3'>
      <form
        className='border-border-strong bg-card focus-within:border-primary flex h-[38px] items-center gap-2 rounded-input border pr-1.5 pl-3 transition-colors'
        onSubmit={(e) => {
          e.preventDefault();
          handleSend();
        }}
      >
        <input
          className='text-ink placeholder:text-ink-5 min-w-0 flex-1 bg-transparent text-body outline-none'
          placeholder='Ask a question an agent might get…'
          value={input}
          onChange={(e) => setInput(e.target.value)}
        />
        <Button
          type='primary'
          size='small'
          htmlType='submit'
          className='size-7 min-w-7 rounded-nav p-0'
          icon={<Icons.arrowUp size={16} />}
          disabled={!input.trim()}
          loading={testQuery.isPending}
          aria-label='Run test query'
        />
      </form>

      <div
        ref={scrollRef}
        className='border-border bg-card flex min-h-0 flex-1 flex-col gap-4 overflow-y-auto rounded-tile border p-4'
      >
        {turns.length === 0 && (
          <div className='m-auto flex flex-col items-center gap-2 p-2 text-center'>
            <Icons.search size={28} className='text-ink-6' />
            <div className='text-ink text-sm font-medium'>{indexed ? 'Nothing searched yet' : 'Nothing to search yet'}</div>
            <div className='text-ink-3 max-w-[260px] text-meta leading-normal'>
              {indexed
                ? 'Results show the chunks retrieval would hand an agent (re-ranked when the knowledge base has a re-ranker), scored, with their source.'
                : 'No chunks are indexed yet. Results will show up here after the first successful index.'}
            </div>
          </div>
        )}
        {turns.map((turn) => {
          const matches = turn.result ? flattenMatches(turn.result) : [];
          const errors = turn.result ? groupErrors(turn.result) : [];
          return (
            <div key={turn.id} className='flex flex-col gap-2'>
              <div className='flex justify-end'>
                <div className='bg-primary text-primary-foreground max-w-[85%] rounded-(--radius-bubble) px-3 py-2 text-body'>
                  {turn.query}
                </div>
              </div>
              {turn.status === 'loading' && <div className='text-ink-4 text-body'>Searching…</div>}
              {turn.status === 'error' && <div className='text-danger-text text-body'>{turn.errorMessage}</div>}
              {turn.status === 'done' && matches.length === 0 && (
                <div className='bg-surface-subtle border-border rounded-tile border p-3'>
                  <div className='text-ink text-body font-medium'>No results found</div>
                  <div className='text-ink-4 mt-0.5 text-xs'>
                    Try a different phrasing, a different embedding model, or add more sources.
                  </div>
                  {errors.map((e) => (
                    <div key={e.knowledgeBaseSlug} className='text-danger-text mt-1 text-caption'>
                      {e.knowledgeBaseSlug}: {e.error}
                    </div>
                  ))}
                </div>
              )}
              {turn.status === 'done' && matches.length > 0 && (
                <div className='flex flex-col gap-2'>
                  <div className='text-ink-4 text-xs'>
                    {matches.length} match{matches.length === 1 ? '' : 'es'} across {turn.result?.knowledgeBasesQueried ?? 0}{' '}
                    knowledge base{turn.result?.knowledgeBasesQueried === 1 ? '' : 's'}
                    {turn.result &&
                    !turn.result.scoresComparableAcrossKnowledgeBases &&
                    turn.result.byKnowledgeBase.length > 1
                      ? ' · scores use different embedding models, not directly comparable'
                      : ''}
                    {isReranked(turn.result) ? ' · re-ranked like a chat turn' : ''}
                  </div>
                  {turn.result && weakKnowledgeBases(turn.result.byKnowledgeBase).length > 0 && (
                    <div className='bg-warning-soft text-warning-text flex items-start gap-2 rounded-tile px-3 py-2 text-xs'>
                      <Icons.warning size={14} className='mt-px shrink-0' />
                      <span>
                        Weak match in {weakKnowledgeBases(turn.result.byKnowledgeBase).join(', ')} — the best result is below the
                        weak-match threshold, so an agent may answer without solid grounding.
                      </span>
                    </div>
                  )}
                  {matches.map((match, i) => (
                    <div key={i} className='border-border bg-card rounded-tile border p-3'>
                      <div className='mb-1.5 flex flex-wrap items-center gap-1.5'>
                        <Tag color={STATUS_COLORS[scoreTone(match.score)]} style={{ margin: 0 }}>
                          {match.score === null ? 'score n/a' : `score ${match.score.toFixed(3)}`}
                        </Tag>
                        {(match as RerankedMatch).rerankScore != null && (
                          <Tag style={{ margin: 0 }}>rerank {(match as RerankedMatch).rerankScore!.toFixed(3)}</Tag>
                        )}
                        {relevanceDetails(match).map((part) => (
                          <Tag key={part} style={{ margin: 0 }}>
                            {part}
                          </Tag>
                        ))}
                        <span className='text-ink-4 font-mono text-caption'>{match.knowledgeBaseSlug}</span>
                      </div>
                      <Paragraph
                        style={{ fontSize: 'var(--font-size-xs)', marginBottom: match.sourceUri ? 4 : 0, whiteSpace: 'pre-wrap' }}
                        ellipsis={{ rows: 4, expandable: true, symbol: 'more' }}
                      >
                        {match.text}
                      </Paragraph>
                      {match.sourceUri && (
                        <div className='text-ink-4 truncate font-mono text-caption' title={match.sourceUri}>
                          {match.sourceUri}
                        </div>
                      )}
                    </div>
                  ))}
                  {errors.map((e) => (
                    <div key={e.knowledgeBaseSlug} className='text-danger-text text-caption'>
                      {e.knowledgeBaseSlug}: {e.error}
                    </div>
                  ))}
                </div>
              )}
            </div>
          );
        })}
      </div>
    </div>
  );
}

/**
 * "Test retrieval" — tests retrieval quality only (no LLM call) across every published knowledge
 * base in the environment, over `POST /api/v1/environments/{envId}/knowledge-bases/test-query`
 * (see `api/service.ts`'s `testQueryEnvironmentKnowledgeBases`). 2026-11 redesign:
 * no longer a 720px Modal opened from a header button — the panel is docked inline in the
 * knowledge-base page's right rail (`knowledge-bases-view.tsx`), query box on top, scrolling
 * result history beneath. File keeps its old `-drawer` name (see `features/platform/CLAUDE.md`).
 */
export { KbTestQueryPanel };
