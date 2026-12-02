'use client';

/**
 * Step 2 — Credentials: the preset's labelled fields (API key, project, space id, public / secret
 * key…; the backend builds the vendor headers from them, contract §6), or a key/value header
 * editor for a generic OTLP collector. Secrets are write-only: in manage mode a stored one shows as
 * "Set" with a Replace action. Values are stored encrypted on the destination (no `secrets.X`
 * environment reference: a destination is project-level, see the contract).
 */

import { Icon } from '@/components/icons';
import {
  Field,
  FieldHelp,
  SelectBox,
  Segmented,
  StepHeading,
  TextInput,
  WizardCallout
} from '@/components/platform/connection-wizard/primitives';
import { SecondaryButton } from '@/components/platform/connection-wizard/wizard-shell';
import { cn } from '@/lib/utils';
import * as React from 'react';
import type { ObservabilityPreset, ObservabilityPresetField } from '../../api/types';
import type { HeaderRow } from '../../lib/headers-patch';
import { emptyRow, presetFields, usesFreeHeaders } from './state';

export function CredentialsStep({
  preset,
  fields,
  onField,
  secretsSet,
  replacing,
  onReplace,
  headerRows,
  onHeaderRows,
  errors,
  showErrors,
  manage
}: {
  preset: ObservabilityPreset;
  fields: Record<string, string>;
  onField: (key: string, value: string) => void;
  secretsSet: string[];
  replacing: string[];
  /** Toggle a stored secret's Replace input (`false` = keep the stored value). */
  onReplace: (key: string, replace: boolean) => void;
  headerRows: HeaderRow[];
  onHeaderRows: (rows: HeaderRow[]) => void;
  errors: Record<string, string>;
  showErrors: boolean;
  manage: boolean;
}) {
  const specs = presetFields(preset);
  const free = usesFreeHeaders(preset);
  const anyRequired = specs.some((f) => f.required);
  return (
    <>
      <StepHeading
        title={`Connect to ${preset.label}`}
        description={
          free
            ? 'Add the headers your collector expects, if any. Values are stored encrypted and never shown again.'
            : anyRequired
              ? `Paste what ${preset.label} gave you. We turn it into the right request headers.`
              : `Only needed if your ${preset.label} asks for it. Leave empty otherwise.`
        }
      />
      <div className='flex max-w-[566px] flex-col gap-5'>
        {specs.map((f) => (
          <PresetField
            key={f.key}
            spec={f}
            value={fields[f.key] ?? ''}
            onChange={(v) => onField(f.key, v)}
            stored={secretsSet.includes(f.key)}
            replacing={replacing.includes(f.key)}
            onReplace={(r) => onReplace(f.key, r)}
            error={showErrors ? errors[f.key] : undefined}
          />
        ))}
        {free && <HeadersEditor rows={headerRows} onChange={onHeaderRows} errors={showErrors ? errors : {}} />}
        <div className='text-meta text-ink-4 flex items-start gap-2 leading-normal'>
          <Icon name='lock' size={16} className='mt-px shrink-0' />
          <span>
            Stored encrypted on this destination and only sent to {preset.label}.
            {manage ? ' Saved secrets are never shown again; replace one to change it.' : ''}{' '}
            {preset.docsUrl && (
              <a href={preset.docsUrl} target='_blank' rel='noreferrer' className='text-primary inline-flex items-center gap-0.5 font-medium'>
                {preset.label} docs <Icon name='open_in_new' size={13} />
              </a>
            )}
          </span>
        </div>
      </div>
    </>
  );
}

function PresetField({
  spec,
  value,
  onChange,
  stored,
  replacing,
  onReplace,
  error
}: {
  spec: ObservabilityPresetField;
  value: string;
  onChange: (v: string) => void;
  stored: boolean;
  replacing: boolean;
  onReplace: (replace: boolean) => void;
  error?: string;
}) {
  const id = `obs-field-${spec.key}`;
  const label = `${spec.label}${spec.required ? '' : ' · optional'}`;
  const help = spec.help ?? undefined;
  if (spec.kind === 'select') {
    const options = spec.options ?? [];
    return (
      <Field label={label} help={help} error={error}>
        {options.length <= 3 ? (
          <Segmented value={value || options[0]?.value || ''} onChange={onChange} options={options} />
        ) : (
          <SelectBox id={id} value={value || null} onChange={onChange} options={options} />
        )}
      </Field>
    );
  }
  if (spec.kind === 'secret') {
    if (stored && !replacing) {
      return (
        <Field label={label} help={help}>
          <div className='bg-surface-subtle border-border-strong flex h-10 items-center gap-2 rounded-input border px-3'>
            <Icon name='lock' size={16} className='text-success-text shrink-0' />
            <span className='text-body text-success-text flex-1 font-medium'>Set</span>
            <span className='text-ink-5 font-mono text-xs'>••••••••</span>
            <SecondaryButton size='sm' onClick={() => onReplace(true)}>
              Replace
            </SecondaryButton>
          </div>
        </Field>
      );
    }
    return (
      <Field
        label={label}
        htmlFor={id}
        help={help}
        error={error}
        aside={
          stored ? (
            <button
              type='button'
              onClick={() => {
                onChange('');
                onReplace(false);
              }}
              className='text-meta text-primary font-medium hover:underline'
            >
              Keep the saved one
            </button>
          ) : undefined
        }
      >
        <SecretInput id={id} value={value} onChange={onChange} placeholder={spec.placeholder ?? undefined} invalid={!!error} autoFocus={stored} />
      </Field>
    );
  }
  return (
    <Field label={label} htmlFor={id} help={help} error={error}>
      <TextInput
        id={id}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        placeholder={spec.placeholder ?? undefined}
        invalid={!!error}
        autoComplete='off'
        spellCheck={false}
      />
    </Field>
  );
}

function SecretInput({
  id,
  value,
  onChange,
  placeholder,
  invalid,
  autoFocus
}: {
  id?: string;
  value: string;
  onChange: (v: string) => void;
  placeholder?: string;
  invalid?: boolean;
  autoFocus?: boolean;
}) {
  const [shown, setShown] = React.useState(false);
  return (
    <TextInput
      id={id}
      type={shown ? 'text' : 'password'}
      mono
      value={value}
      onChange={(e) => onChange(e.target.value)}
      placeholder={placeholder}
      invalid={invalid}
      autoComplete='new-password'
      spellCheck={false}
      autoFocus={autoFocus}
      suffix={
        <button
          type='button'
          aria-label={shown ? 'Hide value' : 'Show value'}
          onClick={() => setShown((v) => !v)}
          className='text-ink-4 hover:text-ink flex'
        >
          <Icon name={shown ? 'visibility_off' : 'visibility'} size={17} />
        </button>
      }
    />
  );
}

/** Generic OTLP: header name / value rows. Existing rows are write-only (keep / replace / remove). */
function HeadersEditor({ rows, onChange, errors }: { rows: HeaderRow[]; onChange: (rows: HeaderRow[]) => void; errors: Record<string, string> }) {
  const patch = (key: string, p: Partial<HeaderRow>) => onChange(rows.map((r) => (r.key === key ? { ...r, ...p } : r)));
  return (
    <div className='flex flex-col gap-2'>
      <div className='text-meta font-medium'>Headers</div>
      {rows.length === 0 && <FieldHelp>No headers. Add one if your collector needs auth (e.g. Authorization).</FieldHelp>}
      {rows.map((row) => {
        const err = errors[`header:${row.key}`];
        return (
          <div key={row.key} className='flex flex-col gap-1'>
            <div className='flex flex-col gap-2 sm:flex-row sm:items-center'>
              {row.existing ? (
                <div className='bg-surface-subtle border-border text-body flex h-10 items-center truncate rounded-input border px-3 font-mono sm:w-[200px] sm:shrink-0'>
                  {row.name}
                </div>
              ) : (
                <TextInput
                  aria-label='Header name'
                  mono
                  value={row.name}
                  onChange={(e) => patch(row.key, { name: e.target.value })}
                  placeholder='Header name'
                  boxClassName='sm:w-[200px] sm:shrink-0'
                  invalid={!!err}
                  spellCheck={false}
                />
              )}
              <div className='flex min-w-0 flex-1 items-center gap-2'>
                {row.existing && row.action !== 'replace' ? (
                  <span
                    className={cn(
                      'text-body flex h-10 min-w-0 flex-1 items-center gap-1.5',
                      row.action === 'remove' ? 'text-danger-text line-through' : 'text-success-text'
                    )}
                  >
                    <Icon name='lock' size={15} className='shrink-0' />
                    {row.action === 'remove' ? 'Will be removed' : 'Set'}
                  </span>
                ) : (
                  <div className='min-w-0 flex-1'>
                    <SecretInput
                      value={row.value}
                      onChange={(v) => patch(row.key, { value: v })}
                      placeholder={row.existing ? 'New value' : 'Value'}
                      invalid={!!err}
                    />
                  </div>
                )}
                {row.existing ? (
                  row.action === 'keep' ? (
                    <>
                      <SecondaryButton size='sm' onClick={() => patch(row.key, { action: 'replace' })}>
                        Replace
                      </SecondaryButton>
                      <SecondaryButton size='sm' tone='danger' onClick={() => patch(row.key, { action: 'remove' })}>
                        Remove
                      </SecondaryButton>
                    </>
                  ) : (
                    <SecondaryButton size='sm' onClick={() => patch(row.key, { action: 'keep', value: '' })}>
                      {row.action === 'remove' ? 'Undo' : 'Keep'}
                    </SecondaryButton>
                  )
                ) : (
                  <button
                    type='button'
                    aria-label='Remove header row'
                    onClick={() => onChange(rows.filter((r) => r.key !== row.key))}
                    className='text-ink-4 hover:text-ink hover:bg-hover-wash flex size-8 shrink-0 items-center justify-center rounded-button'
                  >
                    <Icon name='close' size={17} />
                  </button>
                )}
              </div>
            </div>
            {err && <FieldHelp tone='danger'>{err}</FieldHelp>}
          </div>
        );
      })}
      <div>
        <SecondaryButton size='sm' icon='add' onClick={() => onChange([...rows, emptyRow()])}>
          Add header
        </SecondaryButton>
      </div>
      {rows.some((r) => r.existing && r.action === 'remove') && (
        <WizardCallout tone='warning'>Removed headers are deleted when you save.</WizardCallout>
      )}
    </div>
  );
}
