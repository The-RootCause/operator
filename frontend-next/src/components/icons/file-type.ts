/**
 * Pure classifiers for "recognizable type" icons (unit-tested in `file-type.test.ts`):
 *   - `fileKind(name, mime)` — an uploaded / repo file's type from its extension or MIME type;
 *   - `builtinToolGlyph(name)` — the `@/components/icons` glyph for a platform built-in tool name.
 * `type-icons.tsx` renders them.
 */
import type { GlyphName } from '@/components/icons';

export const FILE_KINDS = [
  'PDF',
  'WORD',
  'EXCEL',
  'POWERPOINT',
  'MARKDOWN',
  'CSV',
  'JSON',
  'YAML',
  'HTML',
  'XML',
  'TEXT',
  'IMAGE',
  'AUDIO',
  'VIDEO',
  'ARCHIVE',
  'OTHER'
] as const;
export type FileKind = (typeof FILE_KINDS)[number];

const BY_EXT: Record<string, FileKind> = {
  pdf: 'PDF',
  doc: 'WORD',
  docx: 'WORD',
  odt: 'WORD',
  rtf: 'WORD',
  xls: 'EXCEL',
  xlsx: 'EXCEL',
  xlsm: 'EXCEL',
  ods: 'EXCEL',
  ppt: 'POWERPOINT',
  pptx: 'POWERPOINT',
  odp: 'POWERPOINT',
  key: 'POWERPOINT',
  md: 'MARKDOWN',
  markdown: 'MARKDOWN',
  mdx: 'MARKDOWN',
  csv: 'CSV',
  tsv: 'CSV',
  json: 'JSON',
  jsonl: 'JSON',
  ndjson: 'JSON',
  yaml: 'YAML',
  yml: 'YAML',
  html: 'HTML',
  htm: 'HTML',
  xml: 'XML',
  txt: 'TEXT',
  text: 'TEXT',
  log: 'TEXT',
  png: 'IMAGE',
  jpg: 'IMAGE',
  jpeg: 'IMAGE',
  gif: 'IMAGE',
  webp: 'IMAGE',
  svg: 'IMAGE',
  heic: 'IMAGE',
  mp3: 'AUDIO',
  wav: 'AUDIO',
  m4a: 'AUDIO',
  ogg: 'AUDIO',
  mp4: 'VIDEO',
  mov: 'VIDEO',
  webm: 'VIDEO',
  zip: 'ARCHIVE',
  gz: 'ARCHIVE',
  tgz: 'ARCHIVE',
  tar: 'ARCHIVE',
  '7z': 'ARCHIVE'
};

const BY_MIME: ReadonlyArray<readonly [RegExp, FileKind]> = [
  [/^application\/pdf$/, 'PDF'],
  [/wordprocessingml|^application\/msword$|opendocument\.text|^application\/rtf$/, 'WORD'],
  [/spreadsheetml|^application\/vnd\.ms-excel|opendocument\.spreadsheet/, 'EXCEL'],
  [/presentationml|^application\/vnd\.ms-powerpoint|opendocument\.presentation/, 'POWERPOINT'],
  [/^text\/(x-)?markdown$/, 'MARKDOWN'],
  [/^text\/(csv|tab-separated-values)$/, 'CSV'],
  [/json$/, 'JSON'],
  [/yaml$/, 'YAML'],
  [/^text\/html$|xhtml/, 'HTML'],
  [/xml$/, 'XML'],
  [/^text\//, 'TEXT'],
  [/^image\//, 'IMAGE'],
  [/^audio\//, 'AUDIO'],
  [/^video\//, 'VIDEO'],
  [/zip|gzip|x-tar|x-7z/, 'ARCHIVE']
];

/** File type from a file name / path / URL (extension first) and/or MIME type. */
export function fileKind(name?: string | null, mime?: string | null): FileKind {
  const base = (name ?? '').split(/[?#]/)[0].split('/').pop() ?? '';
  const dot = base.lastIndexOf('.');
  if (dot > 0) {
    const ext = base.slice(dot + 1).toLowerCase();
    if (BY_EXT[ext]) return BY_EXT[ext];
  }
  const m = (mime ?? '').toLowerCase().split(';')[0].trim();
  if (m) for (const [re, kind] of BY_MIME) if (re.test(m)) return kind;
  return 'OTHER';
}

/** Platform built-in tools (backend `request_human_handoff`, `delegate_to_<agent>`, …). */
export type BuiltinToolGlyph = Extract<GlyphName, 'support_agent' | 'undo' | 'fork_right'>;

export function builtinToolGlyph(name: string | null | undefined): BuiltinToolGlyph | null {
  if (!name) return null;
  if (name === 'request_human_handoff') return 'support_agent';
  if (name === 'return_to_caller') return 'undo';
  if (/^(delegate_to|transfer_to)_/.test(name)) return 'fork_right';
  return null;
}
