/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import type { EnvKbTestQueryGroup } from '@/types/platform';
import { anyReranked, relevanceDetails, weakKnowledgeBases } from './test-query-display';

const group = (slug: string, extra: Partial<EnvKbTestQueryGroup> = {}): EnvKbTestQueryGroup => ({
  knowledgeBaseId: slug,
  knowledgeBaseSlug: slug,
  embeddingModelConfigId: null,
  matches: [],
  error: null,
  ...extra
});

describe('test-query display', () => {
  test('weak KBs exclude failed groups and unknown verdicts', () => {
    expect(
      weakKnowledgeBases([
        group('a', { weakHit: true }),
        group('b', { weakHit: false }),
        group('c', { weakHit: true, error: 'unreachable' }),
        group('d')
      ])
    ).toEqual(['a']);
  });

  test('re-ranked by a connection or an LLM', () => {
    expect(anyReranked([group('a')])).toBe(false);
    expect(anyReranked([group('a', { llmRerankModelConfigId: 'm1' })])).toBe(true);
    expect(anyReranked([group('a', { rerankerId: 'r1' })])).toBe(true);
  });

  test('relevance details', () => {
    expect(relevanceDetails({ relevance: 0.81234, retrievalSource: 'vector+keyword', rrfScore: 0.0325 })).toEqual([
      'relevance 0.812',
      'vector+keyword',
      'rrf 0.0325'
    ]);
    expect(relevanceDetails({})).toEqual([]);
  });
});
