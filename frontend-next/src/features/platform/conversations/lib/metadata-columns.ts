// Pluggable extra list-page columns sourced from `ConversationSummary.metadata` (a generic
// per-conversation `jsonb` scaffold — see that field's doc comment in `src/types/platform.ts`). A
// future non-participating classifier (e.g. an "intent" tagger) would write real keys there via
// `PATCH /api/v1/conversations/{id}/metadata`; adding a real entry to `METADATA_COLUMNS` is meant to
// be the entire frontend change needed to surface it as a column on `conversations-list-view.tsx`.
//
// Deliberately empty today: there's no real classifier yet to configure a column for. The list
// renders its own CSS-grid table, so each entry becomes one extra `120px` grid track.

import type { ConversationSummary } from '@/types/platform';

export interface MetadataColumnDef {
  /** The `ConversationSummary.metadata` key this column reads. */
  key: string;
  header: string;
}

export const METADATA_COLUMNS: MetadataColumnDef[] = [];

export function metadataCellValue(record: ConversationSummary, key: string): string {
  const value = record.metadata?.[key];
  return value === undefined || value === null ? '—' : String(value);
}
