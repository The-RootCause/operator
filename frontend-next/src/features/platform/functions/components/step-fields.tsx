'use client';

/**
 * Small field building blocks for the function editor: labelled field with inline error, step
 * target select, key/value row editor, templated textarea with click-to-insert context variables,
 * and the structured-output JSON Schema editor (with a flat-object field builder).
 */
import * as React from 'react';
import { Input, Segmented, Select, Switch, Tooltip } from 'antd';
import type { TextAreaRef } from 'antd/es/input/TextArea';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import {
  fieldRowsToSchemaText,
  SCHEMA_FIELD_TYPES,
  schemaToFieldRows,
  uid,
  type KvRow,
  type SchemaFieldRow,
  type SchemaFieldType
} from '../lib/definition';

export function Field({
  label,
  hint,
  error,
  children,
  className,
  required
}: {
  label: React.ReactNode;
  hint?: React.ReactNode;
  error?: string[] | string;
  children: React.ReactNode;
  className?: string;
  required?: boolean;
}) {
  const errors = Array.isArray(error) ? error : error ? [error] : [];
  return (
    <div className={cn('flex min-w-0 flex-col gap-1', className)}>
      <span className='text-ink-2 text-meta font-medium'>
        {label}
        {required && <span className='text-danger-text'> *</span>}
      </span>
      {children}
      {hint && errors.length === 0 && <span className='text-ink-4 text-caption'>{hint}</span>}
      {errors.map((e) => (
        <span key={e} className='text-danger-text text-caption'>
          {e}
        </span>
      ))}
    </div>
  );
}

/** Select of other step ids. Empty = "none" (ends the run for `next`). */
export function TargetSelect({
  value,
  onChange,
  stepIds,
  selfId,
  emptyLabel = 'End run here',
  error
}: {
  value: string;
  onChange: (v: string) => void;
  stepIds: string[];
  selfId: string;
  emptyLabel?: string;
  error?: boolean;
}) {
  const options = stepIds
    .filter((id) => id && id !== selfId)
    .map((id) => ({ value: id, label: <span className='font-mono'>{id}</span> }));
  // Keep a dangling reference visible (it's what validation is complaining about).
  if (value && !options.some((o) => o.value === value)) {
    options.push({
      value,
      label: <span className='text-danger-text font-mono'>{value} (missing)</span>
    });
  }
  return (
    <Select
      value={value || undefined}
      onChange={(v) => onChange(v ?? '')}
      allowClear
      placeholder={emptyLabel}
      options={options}
      status={error ? 'error' : undefined}
      className='w-full'
    />
  );
}

/** Ordered key/value rows (templated map fields). */
export function KvEditor({
  rows,
  onChange,
  keyPlaceholder = 'key',
  valuePlaceholder = '{{ steps.x }} or a literal',
  addLabel = 'Add entry'
}: {
  rows: KvRow[];
  onChange: (rows: KvRow[]) => void;
  keyPlaceholder?: string;
  valuePlaceholder?: string;
  addLabel?: string;
}) {
  const update = (i: number, patch: Partial<KvRow>) =>
    onChange(rows.map((r, j) => (j === i ? { ...r, ...patch } : r)));
  return (
    <div className='flex flex-col gap-2'>
      {rows.map((r, i) => (
        <div key={r.uid} className='flex min-w-0 items-start gap-2'>
          <Input
            value={r.key}
            onChange={(e) => update(i, { key: e.target.value })}
            placeholder={keyPlaceholder}
            className='w-1/3 min-w-0 font-mono text-xs'
          />
          <Input
            value={r.value}
            onChange={(e) => update(i, { value: e.target.value })}
            placeholder={valuePlaceholder}
            className='min-w-0 flex-1 font-mono text-xs'
          />
          <button
            type='button'
            aria-label='Remove entry'
            onClick={() => onChange(rows.filter((_, j) => j !== i))}
            className='text-ink-4 hover:text-danger-text hover:bg-hover-wash rounded-nav flex size-8 shrink-0 items-center justify-center'
          >
            <Icons.close size={16} />
          </button>
        </div>
      ))}
      <button
        type='button'
        onClick={() => onChange([...rows, { uid: uid('k'), key: '', value: '' }])}
        className='text-primary hover:text-primary-hover inline-flex w-fit items-center gap-1 text-meta font-medium'
      >
        <Icons.add size={15} />
        {addLabel}
      </button>
    </div>
  );
}

/** Monospace textarea with a row of context-variable chips that insert `{{ var }}` at the cursor. */
export function TemplateTextarea({
  value,
  onChange,
  vars,
  placeholder,
  minRows = 3,
  error,
  wrapInBraces = true
}: {
  value: string;
  onChange: (v: string) => void;
  vars: string[];
  placeholder?: string;
  minRows?: number;
  error?: boolean;
  /** `false` for raw JSONata fields (conditions/expressions) — inserts the bare path. */
  wrapInBraces?: boolean;
}) {
  const ref = React.useRef<TextAreaRef>(null);
  function insert(v: string) {
    const el = ref.current?.resizableTextArea?.textArea;
    const text = wrapInBraces ? `{{ ${v} }}` : v;
    if (!el) {
      onChange(value + text);
      return;
    }
    const start = el.selectionStart ?? value.length;
    const end = el.selectionEnd ?? value.length;
    onChange(value.slice(0, start) + text + value.slice(end));
    requestAnimationFrame(() => {
      el.focus();
      el.setSelectionRange(start + text.length, start + text.length);
    });
  }
  return (
    <div className='flex min-w-0 flex-col gap-1.5'>
      <Input.TextArea
        ref={ref}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        placeholder={placeholder}
        autoSize={{ minRows, maxRows: 18 }}
        status={error ? 'error' : undefined}
        className='font-mono text-xs leading-relaxed'
        spellCheck={false}
      />
      {vars.length > 0 && <VarChips vars={vars} onPick={insert} />}
    </div>
  );
}

export function VarChips({ vars, onPick }: { vars: string[]; onPick: (v: string) => void }) {
  return (
    <div className='flex flex-wrap items-center gap-1'>
      <span className='text-ink-5 mr-0.5 text-caption'>Insert</span>
      {vars.map((v) => (
        <button
          key={v}
          type='button'
          onClick={() => onPick(v)}
          className='border-border bg-surface-subtle text-ink-3 hover:border-primary-border hover:text-primary-text rounded-tag border px-1.5 py-px font-mono text-caption transition-colors'
        >
          {v}
        </button>
      ))}
    </div>
  );
}

/** JSON textarea with live parse feedback. */
export function JsonTextarea({
  value,
  onChange,
  minRows = 6,
  placeholder,
  allowNonJson = false,
  error
}: {
  value: string;
  onChange: (v: string) => void;
  minRows?: number;
  placeholder?: string;
  /** Template strings are fine too (e.g. a webhook body) — only hint, don't flag. */
  allowNonJson?: boolean;
  error?: boolean;
}) {
  let parseError: string | null = null;
  if (value.trim()) {
    try {
      JSON.parse(value);
    } catch (e) {
      parseError = e instanceof Error ? e.message : 'Invalid JSON';
    }
  }
  return (
    <div className='flex min-w-0 flex-col gap-1'>
      <Input.TextArea
        value={value}
        onChange={(e) => onChange(e.target.value)}
        autoSize={{ minRows, maxRows: 24 }}
        placeholder={placeholder}
        spellCheck={false}
        status={error || (parseError && !allowNonJson) ? 'error' : undefined}
        className='font-mono text-xs leading-relaxed'
      />
      {parseError && (
        <span className={cn('text-caption', allowNonJson ? 'text-ink-4' : 'text-danger-text')}>
          {allowNonJson ? 'Not JSON — sent as a template string.' : parseError}
        </span>
      )}
    </div>
  );
}

/** Structured-output schema: a flat-object field builder, or raw JSON for anything richer. */
export function SchemaEditor({
  value,
  onChange,
  error
}: {
  value: string;
  onChange: (v: string) => void;
  error?: string[];
}) {
  const rows = schemaToFieldRows(value);
  const [mode, setMode] = React.useState<'fields' | 'json'>(rows ? 'fields' : 'json');
  const effective = mode === 'fields' && rows ? 'fields' : 'json';

  const setRows = (next: SchemaFieldRow[]) => onChange(fieldRowsToSchemaText(next));
  const update = (i: number, patch: Partial<SchemaFieldRow>) =>
    rows && setRows(rows.map((r, j) => (j === i ? { ...r, ...patch } : r)));
  const addField = () => {
    if (!rows) return;
    const used = new Set(rows.map((r) => r.name));
    let n = rows.length + 1;
    while (used.has(`field${n}`)) n++;
    setRows([...rows, { name: `field${n}`, type: 'string', required: true, description: '' }]);
  };

  return (
    <div className='flex min-w-0 flex-col gap-2'>
      <div className='flex items-center gap-2'>
        <Segmented
          size='small'
          value={effective}
          onChange={(v) => setMode(v as 'fields' | 'json')}
          options={[
            {
              value: 'fields',
              disabled: !rows,
              label: (
                <Tooltip
                  title={
                    rows ? undefined : 'Only flat objects of string/number/integer/boolean fields'
                  }
                >
                  <span>Fields</span>
                </Tooltip>
              )
            },
            { value: 'json', label: 'JSON Schema' }
          ]}
        />
        <span className='text-ink-4 text-caption'>
          The model must answer with a JSON object matching this schema.
        </span>
      </div>
      {effective === 'fields' && rows ? (
        <div className='flex flex-col gap-2'>
          {rows.length === 0 && <div className='text-ink-4 text-meta'>No fields yet.</div>}
          {rows.map((r, i) => (
            <div key={i} className='flex min-w-0 flex-wrap items-center gap-2'>
              <Input
                value={r.name}
                onChange={(e) => update(i, { name: e.target.value.replace(/\s/g, '_') })}
                placeholder='name'
                className='w-36 font-mono text-xs'
              />
              <Select
                value={r.type}
                onChange={(t: SchemaFieldType) => update(i, { type: t })}
                options={SCHEMA_FIELD_TYPES.map((t) => ({ value: t, label: t }))}
                className='w-28'
              />
              <div className='text-ink-3 flex items-center gap-1.5 text-meta'>
                <Switch
                  size='small'
                  checked={r.required}
                  onChange={(c) => update(i, { required: c })}
                  aria-label='Required'
                />
                Required
              </div>
              <Input
                value={r.description}
                onChange={(e) => update(i, { description: e.target.value })}
                placeholder='Description (helps the model)'
                className='min-w-[160px] flex-1'
              />
              <button
                type='button'
                aria-label='Remove field'
                onClick={() => setRows(rows.filter((_, j) => j !== i))}
                className='text-ink-4 hover:text-danger-text hover:bg-hover-wash rounded-nav flex size-8 shrink-0 items-center justify-center'
              >
                <Icons.close size={16} />
              </button>
            </div>
          ))}
          <button
            type='button'
            onClick={addField}
            className='text-primary hover:text-primary-hover inline-flex w-fit items-center gap-1 text-meta font-medium'
          >
            <Icons.add size={15} />
            Add field
          </button>
        </div>
      ) : (
        <JsonTextarea value={value} onChange={onChange} minRows={8} error={!!error?.length} />
      )}
      {error?.map((e) => (
        <span key={e} className='text-danger-text text-caption'>
          {e}
        </span>
      ))}
    </div>
  );
}
