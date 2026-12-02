// Where a turn's steps go relative to its replies (Transcript tab). Steps and replies are ordered by
// their real timestamps instead of "all steps, then all replies": a reply written before a hand-off
// (an agent's preface before a transfer, a greeting) sits above the steps that followed it, and
// steps that ran after a reply (a closing state write, a follow-up tool) sit below it.
//
// Consecutive steps form one group — what "Show steps" off collapses to a single "N steps" row, so
// a collapsed group still sits before or after the reply it belongs with. Pure and framework-free.

import type { MessageTimelineEvent } from '@/types/platform';
import type { ActivityNode } from './timeline-nesting';
import { ts } from './format';

export type PlacedSegment =
  | { kind: 'steps'; nodes: ActivityNode[]; startMs: number }
  | { kind: 'reply'; reply: MessageTimelineEvent; startMs: number };

/** Start instant of an activity node (a delegation starts at its invocation start). */
export function nodeStartMs(node: ActivityNode): number {
  return ts(node.kind === 'delegation' ? node.start.timestamp : node.event.timestamp);
}

/**
 * Interleaves `activity` (already nested) and `replies` by timestamp. On a tie a step goes first —
 * a step and the reply it produced can share a millisecond, and the reply is the outcome. Input
 * order is kept among equal timestamps of the same kind.
 */
export function placeSteps(activity: ActivityNode[], replies: MessageTimelineEvent[]): PlacedSegment[] {
  type Item = { kind: 'step'; node: ActivityNode; at: number; i: number } | { kind: 'reply'; reply: MessageTimelineEvent; at: number; i: number };
  const items: Item[] = [
    ...activity.map((node, i): Item => ({ kind: 'step', node, at: nodeStartMs(node), i })),
    ...replies.map((reply, i): Item => ({ kind: 'reply', reply, at: ts(reply.timestamp), i }))
  ];
  items.sort((a, b) => {
    const at = (Number.isFinite(a.at) ? a.at : 0) - (Number.isFinite(b.at) ? b.at : 0);
    if (at !== 0) return at;
    if (a.kind !== b.kind) return a.kind === 'step' ? -1 : 1;
    return a.i - b.i;
  });

  const out: PlacedSegment[] = [];
  for (const item of items) {
    if (item.kind === 'reply') {
      out.push({ kind: 'reply', reply: item.reply, startMs: item.at });
      continue;
    }
    const last = out.at(-1);
    if (last?.kind === 'steps') last.nodes.push(item.node);
    else out.push({ kind: 'steps', nodes: [item.node], startMs: item.at });
  }
  return out;
}

/** "3 steps" / "1 step". */
export function stepCountLabel(count: number): string {
  return `${count} step${count === 1 ? '' : 's'}`;
}
