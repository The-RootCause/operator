/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import { editModeLine, protectionDescription } from './protection';

describe('environment protection copy', () => {
  test('an open environment saves directly in either mode', () => {
    expect(editModeLine(false, false)).toBe('Edits here are saved directly.');
    expect(editModeLine(false, true)).toBe('Edits here are saved directly.');
  });

  test('protected git environment: merge requests', () => {
    expect(editModeLine(true, false)).toContain('open a merge request');
    expect(protectionDescription(false)).toBe('Edits become pull requests (merge requests) instead of direct commits.');
  });

  test('protected gitless environment: merges only', () => {
    expect(editModeLine(true, true)).toContain('only by merging another environment into it');
    expect(protectionDescription(true)).toContain('only by merging another environment into it');
  });
});
