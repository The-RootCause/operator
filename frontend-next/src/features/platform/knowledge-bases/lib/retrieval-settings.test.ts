/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import { buildRetrievalPayload, editsFromView, retrievalEditsEqual } from './retrieval-settings';

describe('KB retrieval settings', () => {
  test('defaults from an empty view', () => {
    expect(editsFromView(undefined)).toEqual({
      mode: 'vector',
      minRelevance: null,
      llmRerankModelConfigId: null,
      keywordLanguage: 'simple',
      weakHitThreshold: null
    });
    // The effective view always carries 0.5: that's the default, not an explicit setting.
    expect(editsFromView({ weakHitThreshold: 0.5 }).weakHitThreshold).toBeNull();
    expect(editsFromView({ weakHitThreshold: 0.7 }).weakHitThreshold).toBe(0.7);
  });

  test('merges into the stored object and keeps other keys', () => {
    const stored = { topK: 8, rerankerId: 'r1' };
    const payload = buildRetrievalPayload(stored, {
      mode: 'hybrid',
      minRelevance: 0.4,
      llmRerankModelConfigId: null,
      keywordLanguage: 'english',
      weakHitThreshold: 0.65
    });
    expect(payload).toEqual({
      topK: 8,
      rerankerId: 'r1',
      mode: 'hybrid',
      minRelevance: 0.4,
      keywordLanguage: 'english',
      weakHitThreshold: 0.65
    });
    expect(stored).toEqual({ topK: 8, rerankerId: 'r1' });
  });

  test('back to defaults removes the keys instead of storing them', () => {
    const payload = buildRetrievalPayload(
      { mode: 'hybrid', minRelevance: 0.3, keywordLanguage: 'german', llmRerankModelConfigId: 'm1', topK: 3, weakHitThreshold: 0.6 },
      { mode: 'vector', minRelevance: null, llmRerankModelConfigId: null, keywordLanguage: 'simple', weakHitThreshold: 0.5 }
    );
    expect(payload).toEqual({ topK: 3 });
  });

  test('equality', () => {
    const a = editsFromView({ mode: 'hybrid', minRelevance: 0.2 });
    expect(retrievalEditsEqual(a, { ...a })).toBe(true);
    expect(retrievalEditsEqual(a, { ...a, minRelevance: 0.3 })).toBe(false);
  });
});
