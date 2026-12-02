/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import type { DiscoveredModel } from '@/features/platform/connections/types';
import {
  defaultSelection,
  deleteConfirmText,
  fallbackNote,
  formatContext,
  formatInt,
  fromDetail,
  limitsPayload,
  mergeSelection,
  normalizeRoles,
  promptCacheSupport
} from './state';

const LIST: DiscoveredModel[] = [
  { id: 'llama3.3', kind: 'CHAT_TOOLS', contextTokens: 131072 },
  { id: 'qwen2.5:3b', kind: 'CHAT', contextTokens: 32768 },
  { id: 'nomic-embed-text', kind: 'EMBEDDING', contextTokens: 8192 }
];

const role = (models: { id: string; role: string | null }[], id: string) => models.find((m) => m.id === id)?.role ?? null;

describe('a new connection does not silently take the project default', () => {
  test('first connection in the project gets both defaults', () => {
    const models = defaultSelection(LIST);
    expect(role(models, 'llama3.3')).toBe('DEFAULT_CHAT');
    expect(role(models, 'nomic-embed-text')).toBe('DEFAULT_EMBEDDING');
  });

  test('defaults held by another connection are not preselected', () => {
    const models = defaultSelection(LIST, { chat: true, embedding: true });
    expect(models.filter((m) => m.enabled).map((m) => m.id)).toEqual(['llama3.3', 'qwen2.5:3b', 'nomic-embed-text']);
    expect(models.every((m) => m.role === null)).toBe(true);
  });

  test('normalizing never fills a role another connection holds…', () => {
    const models = normalizeRoles(LIST, defaultSelection(LIST, { chat: true, embedding: false }), { chat: true, embedding: false });
    expect(role(models, 'llama3.3')).toBeNull();
    expect(role(models, 'nomic-embed-text')).toBe('DEFAULT_EMBEDDING');
  });

  test('…but keeps an explicit "Make default" and moves it when its model is turned off', () => {
    const picked = defaultSelection(LIST, { chat: true, embedding: true }).map((m) =>
      m.id === 'llama3.3' ? { ...m, role: 'DEFAULT_CHAT' as const } : m
    );
    const kept = normalizeRoles(LIST, picked, { chat: true, embedding: true });
    expect(role(kept, 'llama3.3')).toBe('DEFAULT_CHAT');
    const turnedOff = normalizeRoles(
      LIST,
      kept.map((m) => (m.id === 'llama3.3' ? { ...m, enabled: false } : m)),
      { chat: true, embedding: true }
    );
    expect(role(turnedOff, 'llama3.3')).toBeNull();
    expect(role(turnedOff, 'qwen2.5:3b')).toBe('DEFAULT_CHAT');
  });

  test('opening a saved non-default connection does not hand it the default', () => {
    const saved = [
      { id: 'llama3.3', enabled: true, role: null },
      { id: 'nomic-embed-text', enabled: true, role: null }
    ];
    const merged = mergeSelection(LIST, saved, { chat: true, embedding: true });
    expect(merged.models.every((m) => m.role === null)).toBe(true);
  });
});

const label = (p: string) => p;

describe('the delete confirmation names the outcome', () => {
  test('names the model that becomes the default', () => {
    const text = deleteConfirmText(
      {
        roles: [
          {
            role: 'DEFAULT_CHAT',
            modelConfigId: 'mc-1',
            modelId: 'qwen2.5:3b',
            connectionId: 'c-1',
            connectionName: 'Ollama (local)',
            provider: 'OLLAMA'
          }
        ]
      },
      label
    );
    expect(text).toContain('Ollama (local) · qwen2.5:3b becomes the default chat model');
  });

  test('says when a default is left unset', () => {
    const text = deleteConfirmText(
      {
        roles: [
          { role: 'DEFAULT_EMBEDDING', modelConfigId: null, modelId: null, connectionId: null, connectionName: null, provider: null }
        ]
      },
      label
    );
    expect(text).toContain('will have no default embedding model');
  });

  test('no default held: nothing changes', () => {
    expect(deleteConfirmText({ roles: [] }, label)).toContain('The project defaults don’t change');
  });
});

describe('R3 group 3: a saved connection whose endpoint is unreachable', () => {
  test('missing numbers render as an em dash instead of crashing the Models step', () => {
    expect(formatInt(null)).toBe('—');
    expect(formatInt(undefined)).toBe('—');
    expect(formatInt(4096)).toBe('4,096');
    expect(formatContext(null)).toBe('—');
  });

  test('a detail without limits yields null limits, not a crash', () => {
    const base = { limits: { maxOutputTokens: 4096, timeoutSeconds: 60, retries: 2 }, cred: {} } as never;
    const detail = {
      name: 'Ollama',
      credentialMode: 'NONE',
      credentialRef: null,
      keyHint: null,
      baseUrl: 'http://localhost:11434',
      extra: {},
      models: [],
      limits: null,
      fallback: null,
      environments: []
    } as never;
    const d = fromDetail(detail, base);
    expect(d.limits).toEqual({ maxOutputTokens: null, timeoutSeconds: null, retries: null });
    expect(formatInt(d.limits.maxOutputTokens)).toBe('—');
  });
});

describe('R3 group 3: fallback labels read the owning connection\'s own last test', () => {
  test('a passed connection missing a key somewhere is not "last test failed"', () => {
    expect(fallbackNote({ connectionId: 'c1', lastTestStatus: 'PASSED', credentialProblem: true })).toBe(
      ' (no key in some environments)'
    );
    expect(fallbackNote({ connectionId: 'c1', lastTestStatus: 'PASSED', credentialProblem: false })).toBe('');
  });

  test('only a FAILED last test is labelled as failed', () => {
    expect(fallbackNote({ connectionId: 'c1', lastTestStatus: 'FAILED', credentialProblem: false })).toBe(
      ' (last test failed)'
    );
    expect(fallbackNote({ connectionId: null, lastTestStatus: null })).toBe('');
  });
});

describe('prompt caching (limits.promptCache, opt-in)', () => {
  const limits = { maxOutputTokens: 2048, timeoutSeconds: 30, retries: 2 };

  test('off sends exactly the limits a connection without the setting sends', () => {
    expect(limitsPayload(limits)).toEqual(limits);
    expect(limitsPayload({ ...limits, promptCache: null })).toEqual(limits);
    expect('promptCache' in limitsPayload({ ...limits, promptCache: { enabled: false, ttl: '1h' } })).toBe(false);
  });

  test('on sends enabled + ttl', () => {
    expect(limitsPayload({ ...limits, promptCache: { enabled: true, ttl: '1h' } })).toEqual({
      ...limits,
      promptCache: { enabled: true, ttl: '1h' }
    });
  });

  test('a saved connection with caching on is read back; off leaves no key', () => {
    const base = { limits, cred: {} } as never;
    const detail = (promptCache: unknown) =>
      ({
        name: 'Gateway',
        credentialMode: 'NONE',
        credentialRef: null,
        keyHint: null,
        baseUrl: 'https://gateway.example.test/v1',
        extra: {},
        models: [],
        limits: { ...limits, promptCache },
        fallback: null,
        environments: []
      }) as never;
    expect(fromDetail(detail({ enabled: true, ttl: '1h' }), base).limits.promptCache).toEqual({ enabled: true, ttl: '1h' });
    expect(fromDetail(detail({ enabled: true }), base).limits.promptCache).toEqual({ enabled: true, ttl: '5m' });
    expect(fromDetail(detail(undefined), base).limits).toEqual(limits);
  });

  test('only providers with a caching path offer the control', () => {
    expect(promptCacheSupport('ANTHROPIC')).toBe('breakpoints');
    expect(promptCacheSupport('OPENAI_COMPATIBLE')).toBe('breakpoints');
    expect(promptCacheSupport('OPENAI')).toBe('automatic');
    expect(promptCacheSupport('BEDROCK')).toBe('breakpoints');
    expect(promptCacheSupport('OLLAMA')).toBeNull();
    expect(promptCacheSupport('GROQ')).toBeNull();
  });
});
