/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import { tracesUrl } from './traces-url';

describe('tracesUrl', () => {
  test('null when the template is unset or blank', () => {
    expect(tracesUrl({ conversationId: 'c1' }, undefined)).toBeNull();
    expect(tracesUrl({ conversationId: 'c1' }, '')).toBeNull();
    expect(tracesUrl({ conversationId: 'c1' }, '   ')).toBeNull();
  });

  test('a template without placeholders is returned as-is', () => {
    expect(tracesUrl({}, 'https://obs.example.com/traces')).toBe('https://obs.example.com/traces');
  });

  test('substitutes conversationId, sessionId (alias) and traceId', () => {
    expect(tracesUrl({ conversationId: 'c1' }, 'https://o.example.com/sessions/{sessionId}')).toBe(
      'https://o.example.com/sessions/c1'
    );
    expect(tracesUrl({ conversationId: 'c1' }, 'https://o.example.com/c/{conversationId}')).toBe('https://o.example.com/c/c1');
    expect(tracesUrl({ conversationId: 'c1', traceId: 't9' }, 'https://o.example.com/{sessionId}/t/{traceId}')).toBe(
      'https://o.example.com/c1/t/t9'
    );
  });

  test('URL-encodes values', () => {
    expect(tracesUrl({ conversationId: 'a b/c?' }, 'https://o.example.com/?q={sessionId}')).toBe(
      'https://o.example.com/?q=a%20b%2Fc%3F'
    );
  });

  test('null when a used placeholder has no value', () => {
    expect(tracesUrl({}, 'https://o.example.com/sessions/{sessionId}')).toBeNull();
    expect(tracesUrl({ conversationId: 'c1' }, 'https://o.example.com/{sessionId}/{traceId}')).toBeNull();
    expect(tracesUrl({ traceId: '' }, 'https://o.example.com/t/{traceId}')).toBeNull();
  });

  test('unknown braces are left alone', () => {
    expect(tracesUrl({}, 'https://o.example.com/{other}')).toBe('https://o.example.com/{other}');
  });
});
