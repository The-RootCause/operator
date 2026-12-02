import { describe, expect, test } from 'bun:test';
import { subagentEdgeSubtitle } from './request-flow';

describe('subagentEdgeSubtitle', () => {
  test('a TRANSFER edge reads "Transfer", never "delegates"', () => {
    const sub = subagentEdgeSubtitle({ mode: 'TRANSFER', canDelegate: true, canReadOutput: false, isVisible: true });
    expect(sub).toBe('Transfer');
    expect(sub).not.toContain('delegates');
  });

  test('a DELEGATE edge lists its delegation flags', () => {
    expect(subagentEdgeSubtitle({ mode: 'DELEGATE', canDelegate: true, canReadOutput: true, isVisible: true })).toBe(
      'Subagent · delegates, reads output'
    );
  });

  test('hidden edges are marked either way', () => {
    expect(subagentEdgeSubtitle({ mode: 'TRANSFER', canDelegate: true, canReadOutput: false, isVisible: false })).toBe(
      'Transfer · hidden'
    );
    expect(subagentEdgeSubtitle({ mode: 'DELEGATE', canDelegate: false, canReadOutput: false, isVisible: false })).toBe(
      'Subagent · hidden'
    );
  });
});
