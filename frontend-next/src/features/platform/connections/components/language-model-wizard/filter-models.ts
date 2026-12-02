/**
 * Display-only filtering for the Models step's table (search box + kind chips). It never touches the
 * selection: hidden rows keep their enabled/role state and are still saved.
 */

import { MODEL_KIND_LABELS, type DiscoveredModel, type ModelKind } from '@/features/platform/connections/types';

export type KindFilter = 'ALL' | 'CHAT' | 'REASONING' | 'EMBEDDING';

export const KIND_FILTERS: { value: KindFilter; label: string }[] = [
  { value: 'ALL', label: 'All' },
  { value: 'CHAT', label: 'Chat' },
  { value: 'REASONING', label: 'Reasoning' },
  { value: 'EMBEDDING', label: 'Embedding' }
];

/** "Chat" covers both chat kinds (with and without tools). */
export function matchesKind(kind: ModelKind, filter: KindFilter): boolean {
  if (filter === 'ALL') return true;
  if (filter === 'CHAT') return kind === 'CHAT' || kind === 'CHAT_TOOLS';
  return kind === filter;
}

/** Case-insensitive substring match on the model id or its kind label ("Chat · tools"); blank matches all. */
export function filterModels(list: DiscoveredModel[], query: string, kind: KindFilter = 'ALL'): DiscoveredModel[] {
  const q = query.trim().toLowerCase();
  return list.filter(
    (m) =>
      matchesKind(m.kind, kind) &&
      (!q || m.id.toLowerCase().includes(q) || MODEL_KIND_LABELS[m.kind].toLowerCase().includes(q))
  );
}
