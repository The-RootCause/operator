import type { AgentGraphSubagentNode } from '@/types/platform';

/**
 * The request-flow card's subtitle for a subagent edge: a `TRANSFER` edge hands the conversation
 * over ("Transfers"), a `DELEGATE` edge is a tool call that returns output ("Delegates").
 * `canDelegate`/`canReadOutput` are only meaningful for delegation, so they're not shown on a
 * transfer.
 */
export function subagentEdgeSubtitle(s: Pick<AgentGraphSubagentNode, 'mode' | 'canDelegate' | 'canReadOutput' | 'isVisible'>): string {
  const transfer = s.mode === 'TRANSFER';
  const parts = transfer
    ? ['Transfer']
    : ['Subagent', [s.canDelegate && 'delegates', s.canReadOutput && 'reads output'].filter(Boolean).join(', ')];
  if (!s.isVisible) parts.push('hidden');
  return parts.filter(Boolean).join(' · ');
}
