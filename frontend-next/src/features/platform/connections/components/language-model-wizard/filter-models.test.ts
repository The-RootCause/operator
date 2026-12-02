/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import type { DiscoveredModel } from '@/features/platform/connections/types';
import { filterModels, matchesKind } from './filter-models';

const LIST: DiscoveredModel[] = [
  { id: 'GPT-4o', kind: 'CHAT_TOOLS', contextTokens: 128000 },
  { id: 'qwen2.5:3b', kind: 'CHAT', contextTokens: 32768 },
  { id: 'deepseek-r1', kind: 'REASONING', contextTokens: 65536 },
  { id: 'nomic-embed-text', kind: 'EMBEDDING', contextTokens: 8192 }
];
const ids = (l: DiscoveredModel[]) => l.map((m) => m.id);

describe('filterModels', () => {
  test('blank query returns everything, in order', () => {
    expect(ids(filterModels(LIST, ''))).toEqual(ids(LIST));
    expect(ids(filterModels(LIST, '   '))).toEqual(ids(LIST));
  });

  test('matches the id case-insensitively, trimmed', () => {
    expect(ids(filterModels(LIST, ' gpt '))).toEqual(['GPT-4o']);
    expect(ids(filterModels(LIST, 'EMBED'))).toEqual(['nomic-embed-text']);
  });

  test('matches the kind label', () => {
    expect(ids(filterModels(LIST, 'tools'))).toEqual(['GPT-4o']);
    expect(ids(filterModels(LIST, 'reasoning'))).toEqual(['deepseek-r1']);
  });

  test('no match returns an empty list', () => {
    expect(filterModels(LIST, 'claude')).toEqual([]);
  });

  test('kind chips: Chat covers both chat kinds and combines with the query', () => {
    expect(ids(filterModels(LIST, '', 'CHAT'))).toEqual(['GPT-4o', 'qwen2.5:3b']);
    expect(ids(filterModels(LIST, 'qwen', 'CHAT'))).toEqual(['qwen2.5:3b']);
    expect(ids(filterModels(LIST, 'qwen', 'EMBEDDING'))).toEqual([]);
    expect(matchesKind('CHAT_TOOLS', 'REASONING')).toBe(false);
    expect(matchesKind('EMBEDDING', 'ALL')).toBe(true);
  });

  test('never mutates the input list', () => {
    const copy = [...LIST];
    filterModels(LIST, 'x', 'CHAT');
    expect(LIST).toEqual(copy);
  });
});
