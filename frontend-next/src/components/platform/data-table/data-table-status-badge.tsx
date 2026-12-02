// Shared status-tone badge for the shadcn/TanStack `data-table` family — the same 5-tone semantic
// palette used everywhere else in `(platform)` (`components/platform/status-colors.ts`'s
// `STATUS_COLORS`, consumed via antd `<Tag color={STATUS_COLORS[tone]}>` and retinted in
// `globals.css`), just rendered through shadcn's `Badge` instead of antd's `Tag`.
//
// Colors use the same antd preset-color CSS vars `<Tag color="green"|"red"|"gold"|"blue">` draws
// from — confirmed by reading the actual generated CSS rule live (Playwright,
// `document.styleSheets`), NOT by assumption: e.g.
// `.ant-tag.ant-tag-green...ant-tag-outlined { background-color: var(--ant-green-1); ... }`.
// A previous version of this file used the semantic `--ant-color-success-bg`/`-error-bg`/
// `-warning-bg` tokens instead, which LOOK like the right name but are a genuinely different antd
// color system (semantic status tokens, not the named preset-color scale `STATUS_COLORS`/antd
// `Tag`'s `color="green"` actually uses) — verified live that they render visibly different hues in
// dark mode (`--ant-color-success-bg` → `rgb(20,33,0)`, olive; the real `.ant-tag-green` background
// → `rgb(0,29,18)`, teal-green) even though both are nominally "green". Always verify a color-token
// guess this way (read the live generated CSS rule) rather than trusting a plausible-sounding var
// name — this exact mistake is why this comment exists.
//
// `-1` → `-2` step, so status chips get a properly coloured background. Canvas
// pixel-sampling (not just reading the CSS) found antd's own `-1` ramp step is nearly pure white
// for red/gold/blue in this theme (`--ant-red-1` → `#fffbff`, `--ant-gold-1` → `#fffdff`,
// `--ant-blue-1` → `#fcfcff`) — only green's `-1` (`#f4fdeb`) happened to stay visibly tinted, so a
// "Failed" chip rendered with no visible colored background at all next to a clearly pale-green
// "Success" one. `-2` is the smallest step where all four colors are reliably visible
// (`--ant-red-2` → `#fff3f3`, a real pale pink); switched to it for all four tones uniformly, not
// just the three broken ones, so every tone sits at the same relative saturation. `globals.css`'s
// `.ant-tag-*` background override (the antd-`Tag`-side equivalent of this component, via
// `status-tag.tsx`) got the identical change so both render identically, as designed.
//
// Text is `var(--foreground)` (neutral ink, not colored text), no border — matching the antd side's
// retinted look (see `globals.css`'s `.ant-tag-green` etc. override comment). Overrides `Badge`'s
// own default pill radius (`rounded-4xl`) down to `rounded-md`, matching this app's global
// "md radius, no pills for status tags" standard.

import { Badge } from '@/components/ui/badge';
import { cn } from '@/lib/utils';
import type { StatusTone } from '@/components/platform/status-colors';
import type { ReactNode } from 'react';

const TONE_CLASS: Record<StatusTone, string> = {
  // Design-system status tokens (src/styles/tokens.ts) — the same tints the antd `Tag` overrides
  // in globals.css use, so shadcn and antd status pills render identically.
  good: 'bg-success-soft text-success-text',
  bad: 'bg-danger-soft text-danger-text',
  attention: 'bg-warning-soft text-warning-text',
  neutral: 'bg-muted text-muted-foreground',
  primary: 'bg-primary-soft text-primary-text'
};

export function DataTableStatusBadge({ tone, children }: { tone: StatusTone; children: ReactNode }) {
  return (
    <Badge variant='outline' className={cn('rounded-md border-transparent', TONE_CLASS[tone])}>
      {children}
    </Badge>
  );
}
