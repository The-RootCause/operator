import { z } from 'zod';

export const KB_SOURCE_TYPES = ['GIT_FILE', 'URL', 'UPLOADED_OBJECT'] as const;

/**
 * The types the JSON create/edit API accepts. `UPLOADED_OBJECT` is upload-only (multipart
 * `.../sources/upload` picks the stored path server-side); the backend rejects it here with a 400,
 * and an uploaded source can't be re-pointed or re-typed — delete and re-upload instead.
 */
export const KB_EDITABLE_SOURCE_TYPES = ['GIT_FILE', 'URL'] as const;

export const kbSourceFormSchema = z.object({
  sourceType: z.enum(KB_EDITABLE_SOURCE_TYPES),
  uri: z.string().min(1, 'A ref is required')
});

export type KbSourceFormValues = z.infer<typeof kbSourceFormSchema>;

export const KB_SOURCE_FORM_DEFAULTS: KbSourceFormValues = {
  sourceType: 'GIT_FILE',
  uri: ''
};

export const KB_SOURCE_TYPE_HELP: Record<(typeof KB_SOURCE_TYPES)[number], string> = {
  GIT_FILE: 'A file path inside this environment’s repo/branch, e.g. docs/handbook.md',
  URL: 'A public http(s):// URL fetched at reindex time. Private-network and internal hosts are refused unless the server allows them.',
  UPLOADED_OBJECT: 'A path to a file uploaded via "Add content → Import" — set automatically on upload, not hand-edited here'
};

/** Line-level validation for the batch "one URL per line" textarea in `kb-source-batch-form.tsx`. */
export function isValidSourceUrl(line: string): boolean {
  try {
    const url = new URL(line);
    return url.protocol === 'http:' || url.protocol === 'https:';
  } catch {
    return false;
  }
}

export interface ParsedBatchUrls {
  /** Non-empty, de-duplicated, trimmed valid lines, in original order. */
  valid: string[];
  /** 1-based line numbers that are non-empty but fail `isValidSourceUrl`. */
  invalidLineNumbers: number[];
  totalNonEmptyLines: number;
}

export function parseBatchUrls(text: string): ParsedBatchUrls {
  const lines = text.split('\n');
  const valid: string[] = [];
  const seen = new Set<string>();
  const invalidLineNumbers: number[] = [];
  let totalNonEmptyLines = 0;

  lines.forEach((rawLine, index) => {
    const line = rawLine.trim();
    if (!line) return;
    totalNonEmptyLines += 1;
    if (!isValidSourceUrl(line)) {
      invalidLineNumbers.push(index + 1);
      return;
    }
    if (!seen.has(line)) {
      seen.add(line);
      valid.push(line);
    }
  });

  return { valid, invalidLineNumbers, totalNonEmptyLines };
}
