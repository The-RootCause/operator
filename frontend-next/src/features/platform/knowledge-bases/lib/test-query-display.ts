// Display helpers for the "Test retrieval" panel (environment test-query, docs/retrieval.md):
// which knowledge bases came back as a weak match, and the relevance details of one match.
// Pure, framework-free.

import type { EnvKbTestQueryGroup, EnvKbTestQueryMatch } from '@/types/platform';

/** Slugs of the KBs whose result was a weak match (nothing back, or best relevance below that KB's threshold). */
export function weakKnowledgeBases(groups: EnvKbTestQueryGroup[]): string[] {
  return groups.filter((g) => !g.error && g.weakHit === true).map((g) => g.knowledgeBaseSlug);
}

/** True when any KB was re-ranked — by a reranker connection or an LLM re-ranker. */
export function anyReranked(groups: EnvKbTestQueryGroup[]): boolean {
  return groups.some((g) => Boolean(g.rerankerId || g.llmRerankModelConfigId));
}

/** "relevance 0.812 · vector+keyword · rrf 0.0325" — only the parts the backend returned. */
export function relevanceDetails(match: Pick<EnvKbTestQueryMatch, 'relevance' | 'retrievalSource' | 'rrfScore'>): string[] {
  const parts: string[] = [];
  if (typeof match.relevance === 'number') parts.push(`relevance ${match.relevance.toFixed(3)}`);
  if (match.retrievalSource) parts.push(match.retrievalSource);
  if (typeof match.rrfScore === 'number') parts.push(`rrf ${match.rrfScore.toFixed(4)}`);
  return parts;
}
