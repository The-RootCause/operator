'use client';

import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import type * as React from 'react';

/**
 * "Fields" view — one card per changed field of a resource, composed client-side from the two
 * environments' current definitions (same data `DefinitionDiff` renders as one JSON document under
 * "YAML"). Short single-line values render side by side (target left on the removed tint, source
 * right on the added tint, with the changed words highlighted); multi-line text renders as a
 * numbered line diff ("2 lines added"); anything structured falls back to compact JSON side by side.
 */
export interface FieldChange {
  key: string;
  label: string;
  before: unknown;
  after: unknown;
  /**
   * A relation entry (tool grant, KB link, subagent, source) the merge adds or removes. Its value
   * can legitimately be null (a grant with no overrides), so null alone can't tell "added" apart
   * from "not set → not set".
   */
  presence?: 'added' | 'removed';
}

const LABELS: Record<string, string> = {
  name: 'Name',
  description: 'Description',
  instructionsText: 'Instructions',
  modelConfigId: 'Model',
  jsonSchema: 'Parameters',
  implementationBinding: 'Request',
  kind: 'Kind',
  slug: 'Slug',
  sources: 'Sources',
  embeddingModelConfigId: 'Embedding model',
  chunkingConfig: 'Chunking',
  // Canonical YAML field names (gitless merge preview paths are the definition file's keys).
  instructions: 'Instructions',
  model: 'Model',
  tools: 'Tools',
  knowledge_bases: 'Knowledge bases',
  subagents: 'Subagents',
  allow_human_handoff: 'Human handoff',
  shared_instructions: 'Shared instructions',
  guardrails: 'Guardrails',
  runtime: 'Runtime',
  embedding_model: 'Embedding model',
  chunking: 'Chunking',
  vector_database: 'Vector database',
  retrieval: 'Retrieval',
  json_schema: 'Parameters',
  implementation: 'Request',
  param_bindings: 'Parameter bindings',
  trigger_guidance: 'Trigger guidance',
  frontmatter: 'Frontmatter',
  body: 'Body',
  references: 'References',
  variables: 'Variables',
  main_agent: 'Main agent'
};

function humanize(key: string): string {
  const last = key.split('.').pop() ?? key;
  if (LABELS[key]) return LABELS[key];
  if (LABELS[last]) return LABELS[last];
  const words = last.replace(/([a-z])([A-Z])/g, '$1 $2').replaceAll('_', ' ').toLowerCase();
  return words.charAt(0).toUpperCase() + words.slice(1);
}

const RELATION_LABELS: Record<string, string> = {
  toolGrants: 'Tool grant',
  knowledgeBases: 'Knowledge base link',
  subagents: 'Subagent',
  sources: 'Source',
  // Canonical YAML field names.
  tools: 'Tool grant',
  knowledge_bases: 'Knowledge base link',
  references: 'Reference',
  variables: 'Variable'
};

/**
 * Label for a backend gitless merge path (`MergePreviewEntry` / conflict field): a top-level
 * field (`description`), a relation entry (`toolGrants` + key `qa-weather` → "Tool grant ·
 * qa-weather"; a source key is `<TYPE>:<uri or file name>`, shown without the type), or `*` (the
 * whole definition, a delete-vs-change conflict).
 */
export function fieldLabel(field: string, key?: string | null): string {
  if (field === '*') return 'Whole definition';
  if (key == null) return humanize(field);
  const shown = field === 'sources' ? key.slice(key.indexOf(':') + 1) : key;
  return `${RELATION_LABELS[field] ?? humanize(field)} · ${shown}`;
}

function flat(o: Record<string, unknown> | null) {
  const out: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(o ?? {})) {
    if (k === 'spec' && v && typeof v === 'object' && !Array.isArray(v)) {
      for (const [sk, sv] of Object.entries(v as Record<string, unknown>)) out[`spec.${sk}`] = sv;
    } else out[k] = v;
  }
  return out;
}

/** Top-level (and `spec.*`) field differences between two already noise-stripped definitions. */
export function fieldChanges(before: Record<string, unknown> | null, after: Record<string, unknown> | null): FieldChange[] {
  const a = flat(before);
  const b = flat(after);
  const keys = [...new Set([...Object.keys(a), ...Object.keys(b)])];
  return keys
    .filter((k) => JSON.stringify(a[k] ?? null) !== JSON.stringify(b[k] ?? null))
    .map((k) => ({ key: k, label: humanize(k), before: a[k], after: b[k] }));
}

const isText = (v: unknown) => v == null || typeof v === 'string';
const asText = (v: unknown) => (v == null ? '' : typeof v === 'string' ? v : JSON.stringify(v, null, 2));

export function FieldDiffCard({ change, beforeLabel, afterLabel }: { change: FieldChange; beforeLabel: string; afterLabel: string }) {
  const before = asText(change.before);
  const after = asText(change.after);

  if (change.presence) {
    const added = change.presence === 'added';
    const value = added ? change.after : change.before;
    const empty = value == null || (typeof value === 'object' && Object.keys(value as object).length === 0);
    return (
      <FieldCard label={change.label} summary={added ? 'added' : 'removed'}>
        <div
          className={cn(
            'px-4 py-3 text-body-lg leading-[1.55]',
            added ? 'bg-success-soft text-success-text' : 'bg-danger-soft text-danger-text'
          )}
        >
          <div className={cn('mb-1.5 text-caption font-medium tracking-eyebrow uppercase', added ? 'text-success' : 'text-danger')}>
            {added ? `Added to ${beforeLabel}` : `Removed from ${beforeLabel}`}
          </div>
          {empty ? (
            <em className='opacity-60'>{added ? 'No overrides' : 'It had no overrides'}</em>
          ) : (
            <span className='font-mono text-meta break-words whitespace-pre-wrap'>{asText(value)}</span>
          )}
        </div>
      </FieldCard>
    );
  }
  const multiline = isText(change.before) && isText(change.after) && (before.includes('\n') || after.includes('\n') || before.length > 160 || after.length > 160);

  if (multiline) {
    const lines = lineDiff(before.split('\n'), after.split('\n'));
    const added = lines.filter((l) => l.type === 'add').length;
    const removed = lines.filter((l) => l.type === 'del').length;
    const summary = [added && `${added} ${added === 1 ? 'line' : 'lines'} added`, removed && `${removed} ${removed === 1 ? 'line' : 'lines'} removed`]
      .filter(Boolean)
      .join(', ');
    return (
      <FieldCard label={change.label} summary={summary || 'changed'}>
        <div className='font-mono text-meta leading-[1.9]'>
          {lines.map((l, i) => (
            <div
              key={i}
              className={cn(
                'flex px-4',
                l.type === 'same' && 'text-ink-3',
                l.type === 'add' && 'bg-success-soft text-success-text',
                l.type === 'del' && 'bg-danger-soft text-danger-text'
              )}
            >
              <span className={cn('w-7 shrink-0', l.type === 'same' ? 'text-ink-6' : 'opacity-50')}>
                {l.type === 'add' ? `+${l.n}` : l.type === 'del' ? `−${l.n}` : l.n}
              </span>
              <span className='min-w-0 flex-1 break-words whitespace-pre-wrap'>{l.text || ' '}</span>
            </div>
          ))}
        </div>
      </FieldCard>
    );
  }

  const [pre, mid, post] = splitChange(before, after);
  return (
    <FieldCard label={change.label} summary={change.before == null ? 'added' : change.after == null ? 'removed' : 'changed'}>
      <div className='grid grid-cols-2'>
        <div className='bg-danger-soft text-danger-text border-danger-border border-r px-4 py-3 text-body-lg leading-[1.55]'>
          <div className='text-danger mb-1.5 text-caption font-medium tracking-eyebrow uppercase'>{beforeLabel}</div>
          <span className='break-words whitespace-pre-wrap'>{change.before == null ? <em className='opacity-60'>not set</em> : before}</span>
        </div>
        <div className='bg-success-soft text-success-text px-4 py-3 text-body-lg leading-[1.55]'>
          <div className='text-success mb-1.5 text-caption font-medium tracking-eyebrow uppercase'>{afterLabel}</div>
          {change.after == null ? (
            <em className='opacity-60'>not set</em>
          ) : (
            <span className='break-words whitespace-pre-wrap'>
              {pre}
              {mid && <span className='bg-success-border rounded-tag px-0.5'>{mid}</span>}
              {post}
            </span>
          )}
        </div>
      </div>
    </FieldCard>
  );
}

function FieldCard({ label, summary, children }: { label: string; summary: string; children: React.ReactNode }) {
  return (
    <section className='bg-card border-border overflow-hidden rounded-card border'>
      <header className='border-border flex items-center gap-2 border-b px-4 py-2.5 text-meta'>
        <Icons.edit className='text-warning size-4' />
        <span className='text-ink font-semibold'>{label}</span>
        <span className='text-ink-5'>{summary}</span>
      </header>
      {children}
    </section>
  );
}

/** Common word-prefix/suffix split of `after` against `before` → [prefix, changed middle, suffix]. */
function splitChange(before: string, after: string): [string, string, string] {
  const a = before.split(/(\s+)/);
  const b = after.split(/(\s+)/);
  let i = 0;
  while (i < a.length && i < b.length && a[i] === b[i]) i++;
  let j = 0;
  while (j < a.length - i && j < b.length - i && a[a.length - 1 - j] === b[b.length - 1 - j]) j++;
  return [b.slice(0, i).join(''), b.slice(i, b.length - j).join(''), b.slice(b.length - j).join('')];
}

type DiffLine = { type: 'same' | 'add' | 'del'; text: string; n: number };

/** Minimal LCS line diff; line numbers follow the source (after) side, deletions the target side. */
function lineDiff(a: string[], b: string[]): DiffLine[] {
  const m = a.length;
  const n = b.length;
  const dp: number[][] = Array.from({ length: m + 1 }, () => Array.from({ length: n + 1 }, () => 0));
  for (let i = m - 1; i >= 0; i--) for (let j = n - 1; j >= 0; j--) dp[i][j] = a[i] === b[j] ? dp[i + 1][j + 1] + 1 : Math.max(dp[i + 1][j], dp[i][j + 1]);
  const out: DiffLine[] = [];
  let i = 0;
  let j = 0;
  while (i < m || j < n) {
    if (i < m && j < n && a[i] === b[j]) {
      out.push({ type: 'same', text: b[j], n: j + 1 });
      i++;
      j++;
    } else if (j < n && (i >= m || dp[i][j + 1] >= dp[i + 1][j])) {
      out.push({ type: 'add', text: b[j], n: j + 1 });
      j++;
    } else {
      out.push({ type: 'del', text: a[i], n: i + 1 });
      i++;
    }
  }
  return out;
}
