import { type ClassValue, clsx } from 'clsx';
import { extendTailwindMerge } from 'tailwind-merge';

/**
 * tailwind-merge only knows Tailwind's default scales; without this it reads the theme's custom
 * font sizes (`text-body`, `text-caption`, …, see `styles/theme.css`) as text *colors* and drops
 * them when a real color class (e.g. `text-success-text`) follows. Same for the custom shadows
 * and tracking names.
 */
const twMerge = extendTailwindMerge({
  extend: {
    theme: {
      text: ['micro', '3xs', '2xs', 'caption', 'label', 'meta', 'body', 'body-lg', 'title', 'h4', 'stat', 'h3', 'h2', 'h1', 'display-sm', 'display', 'display-lg', 'mark', 'hero'],
      shadow: ['pop', 'modal', 'nav-active'],
      radius: ['2xs', 'mark', 'tag', 'badge', 'nav', 'button', 'input', 'tile', 'avatar', 'card', 'dialog', 'bubble', 'bubble-in'],
      tracking: ['eyebrow', 'snug', 'secret'],
      leading: ['display', 'heading', 'prose', 'code', 'diff', 'editor']
    }
  }
});

export function cn(...inputs: ClassValue[]) {
  return twMerge(clsx(inputs));
}

const RELATIVE_TIME_FORMAT = new Intl.RelativeTimeFormat('en', { numeric: 'auto' });

const RELATIVE_TIME_UNITS: { unit: Intl.RelativeTimeFormatUnit; ms: number }[] = [
  { unit: 'year', ms: 365 * 24 * 60 * 60 * 1000 },
  { unit: 'month', ms: 30 * 24 * 60 * 60 * 1000 },
  { unit: 'day', ms: 24 * 60 * 60 * 1000 },
  { unit: 'hour', ms: 60 * 60 * 1000 },
  { unit: 'minute', ms: 60 * 1000 },
  { unit: 'second', ms: 1000 }
];

/**
 * "3m ago" / "in 2h" style relative timestamp — pair with the exact timestamp in a tooltip.
 */
export function formatRelativeTime(isoTimestamp: string): string {
  const date = new Date(isoTimestamp);
  const diffMs = date.getTime() - Date.now();
  const absMs = Math.abs(diffMs);

  if (absMs < 5000) return 'just now';

  for (const { unit, ms } of RELATIVE_TIME_UNITS) {
    if (absMs >= ms || unit === 'second') {
      return RELATIVE_TIME_FORMAT.format(Math.round(diffMs / ms), unit);
    }
  }
  return RELATIVE_TIME_FORMAT.format(Math.round(diffMs / 1000), 'second');
}

/** Exact, locale-formatted timestamp for tooltips/titles alongside a relative time. */
export function formatExactTime(isoTimestamp: string): string {
  return new Date(isoTimestamp).toLocaleString();
}

export function formatBytes(
  bytes: number,
  opts: {
    decimals?: number;
    sizeType?: 'accurate' | 'normal';
  } = {}
) {
  const { decimals = 0, sizeType = 'normal' } = opts;

  const sizes = ['Bytes', 'KB', 'MB', 'GB', 'TB'];
  const accurateSizes = ['Bytes', 'KiB', 'MiB', 'GiB', 'TiB'];
  if (bytes === 0) return '0 Byte';
  const i = Math.floor(Math.log(bytes) / Math.log(1024));
  return `${(bytes / Math.pow(1024, i)).toFixed(decimals)} ${
    sizeType === 'accurate' ? (accurateSizes[i] ?? 'Bytest') : (sizes[i] ?? 'Bytes')
  }`;
}
