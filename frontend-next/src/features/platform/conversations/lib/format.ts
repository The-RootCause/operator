// Shared formatting helpers for the conversation detail tabs (Transcript / Trace / X-Ray / Events)
// and the Tool calls page — one place for the design's mono duration/offset/clock formats instead
// of the per-file `formatDuration` copies each view used to carry.

/** `388 ms` under a second, `3.40s` above — the design's span/latency label format. */
export function formatMs(ms: number | null | undefined): string {
  if (ms === null || ms === undefined || Number.isNaN(ms)) return '';
  if (ms < 1000) return `${Math.round(ms)} ms`;
  return `${(ms / 1000).toFixed(ms < 10_000 ? 2 : 1)}s`;
}

/** `+1.330s` — offset of an event from its turn/conversation start (Event history rows). */
export function formatOffset(ms: number): string {
  return `+${(Math.max(0, ms) / 1000).toFixed(3)}s`;
}

/** `+620 ms` / `+1.72s` — the compact relative offset shown on transcript step rows. */
export function formatShortOffset(ms: number): string {
  const v = Math.max(0, ms);
  return v < 1000 ? `+${Math.round(v)} ms` : `+${(v / 1000).toFixed(2)}s`;
}

/** `13:52:04.112` — wall-clock with milliseconds. */
export function formatClockMs(input: string | number): string {
  const d = new Date(input);
  if (Number.isNaN(d.getTime())) return String(input);
  const hh = String(d.getHours()).padStart(2, '0');
  const mm = String(d.getMinutes()).padStart(2, '0');
  const ss = String(d.getSeconds()).padStart(2, '0');
  const mmm = String(d.getMilliseconds()).padStart(3, '0');
  return `${hh}:${mm}:${ss}.${mmm}`;
}

/** `Nov 25, 1:52 PM`. */
export function formatDateTime(iso: string): string {
  const d = new Date(iso);
  return Number.isNaN(d.getTime())
    ? iso
    : d.toLocaleString(undefined, { month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' });
}

/** `1:52 PM` today, `Nov 25` otherwise — list-row "Started"/"When" cells. */
export function formatWhen(iso: string): string {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  const now = new Date();
  const sameDay = d.toDateString() === now.toDateString();
  return sameDay
    ? d.toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' })
    : d.toLocaleString(undefined, { month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' });
}

export function truncate(text: string, max = 90): string {
  return text.length > max ? `${text.slice(0, max - 1)}…` : text;
}

/** Compact one-line JSON-ish rendering of an arbitrary value (`"A-0987"`, `{…}`, `3`). */
export function inlineValue(value: unknown, max = 60): string {
  if (value === null || value === undefined) return 'null';
  const text = typeof value === 'string' ? JSON.stringify(value) : JSON.stringify(value);
  return truncate(text ?? String(value), max);
}

export function prettyJson(value: unknown): string {
  if (value === undefined) return '';
  return typeof value === 'string' ? value : JSON.stringify(value, null, 2);
}

export function ts(iso: string): number {
  return new Date(iso).getTime();
}

/**
 * Human summary of a recorded error string. Provider failures are often persisted as the raw JSON
 * response body (`{"error": {"message": "Incorrect API key provided…", …}}`) — pull out the
 * message when it parses; otherwise return the string as-is. Raw text stays in the Raw/JSON views.
 */
export function errorSummary(error: string): string {
  const trimmed = error.trim();
  if (!trimmed.startsWith('{')) return error;
  try {
    const parsed = JSON.parse(trimmed) as { error?: { message?: unknown; code?: unknown } | string; message?: unknown };
    const inner = typeof parsed.error === 'object' && parsed.error ? parsed.error : null;
    const message = inner?.message ?? (typeof parsed.error === 'string' ? parsed.error : parsed.message);
    if (typeof message === 'string' && message) {
      return typeof inner?.code === 'string' ? `${message} (${inner.code})` : message;
    }
  } catch {
    // Not JSON after all — fall through.
  }
  return error;
}
