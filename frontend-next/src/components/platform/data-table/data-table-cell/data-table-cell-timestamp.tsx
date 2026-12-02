// Adapted from the openstatusHQ/data-table-filters registry's `data-table-cell` block. The upstream
// `DataTableCellTimestamp` wraps a `HoverCardTimestamp` (UTC/local/relative rows, a copy-to-clipboard
// button) that pulls in `@date-fns/utc`, a bespoke `useCopyToClipboard` hook, and raw `lucide-react`
// icons — a much bigger dependency footprint than one monospace column needs. This app's
// `formatExactTime`/`formatRelativeTime` (`@/lib/utils`) already cover the exact/relative-time
// split; this component just gives that pairing a monospace treatment instead of reinventing
// timestamp formatting from `date-fns` directly.

import { Tooltip, TooltipContent, TooltipTrigger } from '@/components/ui/tooltip';
import { formatExactTime, formatRelativeTime } from '@/lib/utils';

export function DataTableCellTimestamp({
  date,
  color
}: {
  /** ISO-8601 instant, or anything `formatExactTime`/`formatRelativeTime` already accept. */
  date: string;
  color?: string;
}) {
  return (
    <Tooltip>
      <TooltipTrigger
        render={
          <span className='font-mono whitespace-nowrap' style={color ? { color } : undefined} />
        }
      >
        {formatExactTime(date)}
      </TooltipTrigger>
      <TooltipContent>{formatRelativeTime(date)}</TooltipContent>
    </Tooltip>
  );
}
