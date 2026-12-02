/**
 * Shared semantic status palette for `(platform)/orgs/**` pages. Every status/result/health
 * value rendered as an antd `Tag` pill (sync status, test pass/fail, connection health, review
 * state, ...) should map onto ONE of these five tones, never a sixth ad hoc color per page.
 * `tools-table.tsx`'s `SYNC_STATUS_COLOR` const is the pre-existing pattern this generalizes —
 * prefer importing `STATUS_COLORS` here over redefining a page-local color map.
 *
 * | Tone        | antd `Tag` color | Used for                                            |
 * |-------------|-------------------|------------------------------------------------------|
 * | `good`      | `green`           | pass / live / clean                                   |
 * | `bad`       | `red`             | fail / conflict / error                                |
 * | `attention` | `gold`            | drifted / dirty / needs-attention / pending            |
 * | `neutral`   | `default`         | unreviewed / informational / not applicable            |
 * | `primary`   | `blue`            | links / active selection / info highlight blocks       |
 */
export const STATUS_COLORS = {
  good: 'green',
  bad: 'red',
  attention: 'gold',
  neutral: 'default',
  primary: 'blue'
} as const;

export type StatusTone = keyof typeof STATUS_COLORS;

/**
 * Canonical tone + label for the git-sync `CLEAN`/`DIRTY`/`CONFLICT` enum (`SyncStatus` in
 * `src/types/platform.ts`), used on every agent/tool/knowledge-base row or detail page. Consolidated
 * here (rather than redefined per file with the raw enum text as the label) because the raw enum
 * value ("CLEAN") reads as meaningless to an end user who never sees "dirty"/"clean" used this way elsewhere in the product. Every
 * consumer should import both from here rather than adding a sixth local copy.
 */
export const SYNC_STATUS_TONE = {
  CLEAN: 'good',
  DIRTY: 'attention',
  CONFLICT: 'bad'
} as const satisfies Record<string, StatusTone>;

export const SYNC_STATUS_LABEL = {
  CLEAN: 'Published',
  DIRTY: 'Draft',
  CONFLICT: 'Conflict'
} as const satisfies Record<string, string>;
