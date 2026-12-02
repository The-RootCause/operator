'use client';

/**
 * Credentials pieces shared by all three wizards, in the same visual language as the other steps:
 * wizard heading, 40px fields, the "Saved key | New key" mini segmented control, side-panel summary.
 *
 *  - `ProviderFieldsForm` renders any provider's connection-field schema generically
 *    (`VectorDbField[]`: text | url | select | number), so new catalog providers need no UI change.
 *  - `CredentialPicker` — pick an existing environment secret (`secrets.NAME`) or paste a key that
 *    the backend saves as an environment secret into the chosen environments (contract §0). Shows
 *    which environments have/lack the chosen secret.
 *  - `CredentialsStep` — the full step for language models and rerankers: fields + key + Verify.
 */

import { Icon } from '@/components/icons';
import type { SecretOption } from '@/features/platform/connections/api/service';
import type { VectorDbField, VerifyCredentialsResult } from '@/features/platform/connections/types';
import { cn } from '@/lib/utils';
import type { Environment } from '@/types/platform';
import * as React from 'react';
import { Field, FieldHelp, MonoChip, SelectBox, StepHeading, TextInput } from './primitives';
import { SecondaryButton } from './wizard-shell';

export interface CredentialState {
  mode: 'existing' | 'paste';
  /** `secrets.NAME` when mode = existing. */
  credentialRef: string | null;
  /** Paste mode: env-var name and value, and which environments receive it. */
  secretName: string;
  secretValue: string;
  secretEnvironmentIds: string[];
  /** Provider connection fields (base URL, region, …), keyed by field key. */
  fields: Record<string, string>;
}

export function emptyCredentialState(suggestedSecretName: string, envIds: string[]): CredentialState {
  return {
    mode: 'paste',
    credentialRef: null,
    secretName: suggestedSecretName,
    secretValue: '',
    secretEnvironmentIds: envIds,
    fields: {}
  };
}

/** The credential part of a request body (`credentialRef` | `secretValue` + where to save it). */
export function credentialBody(c: CredentialState) {
  return c.mode === 'existing'
    ? { credentialRef: c.credentialRef }
    : {
        credentialRef: c.secretName ? `secrets.${c.secretName}` : null,
        secretValue: c.secretValue,
        secretName: c.secretName,
        secretEnvironmentIds: c.secretEnvironmentIds
      };
}

/** The ref shown in summaries (`secrets.OPENAI_KEY`). */
export function credentialRefOf(c: CredentialState) {
  return c.mode === 'existing' ? c.credentialRef : c.secretName ? `secrets.${c.secretName}` : null;
}

export function credentialComplete(c: CredentialState, needsKey: boolean) {
  if (!needsKey) return true;
  return c.mode === 'existing' ? !!c.credentialRef : !!c.secretName && c.secretValue.trim().length > 0 && c.secretEnvironmentIds.length > 0;
}

export function fieldsComplete(fields: VectorDbField[], values: Record<string, string>) {
  return fields.every((f) => !f.required || (values[f.key] ?? '').trim().length > 0);
}

/* ------------------------------------------------------------------------------------------- */

export function ProviderFieldsForm({
  fields,
  values,
  onChange,
  idPrefix = 'conn'
}: {
  fields: VectorDbField[];
  values: Record<string, string>;
  onChange: (values: Record<string, string>) => void;
  idPrefix?: string;
}) {
  if (fields.length === 0) return null;
  return (
    <div className='grid grid-cols-1 gap-x-3.5 gap-y-4 @md:grid-cols-2'>
      {fields.map((f) => {
        const id = `${idPrefix}-${f.key}`;
        const set = (v: string) => onChange({ ...values, [f.key]: v });
        const wide = f.type === 'url' || (f.type === 'text' && !f.options);
        return (
          <Field
            key={f.key}
            label={
              <>
                {f.label}
                {!f.required && <span className='text-ink-5 font-normal'> · optional</span>}
              </>
            }
            htmlFor={id}
            help={f.help ?? undefined}
            className={wide && fields.length > 1 && f.type === 'url' ? '@md:col-span-2' : wide && fields.length === 1 ? '@md:col-span-2' : undefined}
          >
            {f.type === 'select' ? (
              <SelectBox
                id={id}
                value={values[f.key] ?? null}
                onChange={set}
                options={(f.options ?? []).map((o) => ({ value: o.value, label: o.label }))}
                placeholder={f.placeholder ?? 'Select…'}
              />
            ) : (
              <TextInput
                id={id}
                type={f.type === 'number' ? 'number' : 'text'}
                inputMode={f.type === 'url' ? 'url' : undefined}
                value={values[f.key] ?? ''}
                onChange={(e) => set(e.target.value)}
                placeholder={f.placeholder ?? undefined}
                mono={f.type === 'url'}
                spellCheck={false}
              />
            )}
          </Field>
        );
      })}
    </div>
  );
}

/* ------------------------------------------------------------------------------------------- */

function MiniSegmented({ value, onChange }: { value: 'existing' | 'paste'; onChange: (v: 'existing' | 'paste') => void }) {
  // "API key  [Saved key | New key]" control: 2px track, 6px radius, 12px items.
  return (
    <div role='radiogroup' className='bg-segmented-track flex gap-0.5 rounded-nav p-0.5 text-xs'>
      {(
        [
          ['existing', 'Saved secret'],
          ['paste', 'Paste a key']
        ] as const
      ).map(([v, l]) => (
        <button
          key={v}
          type='button'
          role='radio'
          aria-checked={value === v}
          onClick={() => onChange(v)}
          className={cn('rounded-tag px-2 py-0.5', value === v ? 'bg-card text-ink font-medium shadow-xs' : 'text-ink-3')}
        >
          {l}
        </button>
      ))}
    </div>
  );
}

function EnvChecks({
  environments,
  selected,
  onChange,
  highlight
}: {
  environments: Environment[];
  selected: string[];
  onChange?: (ids: string[]) => void;
  /** Read-only mode: which env ids have it (others shown red "missing"). */
  highlight?: string[];
}) {
  return (
    <div className='flex flex-wrap gap-2'>
      {environments.map((e) => {
        if (highlight) {
          const has = highlight.includes(e.id);
          return (
            <MonoChip key={e.id} tone={has ? 'neutral' : 'danger'}>
              {has ? e.name : `${e.name} · no key`}
            </MonoChip>
          );
        }
        const on = selected.includes(e.id);
        return (
          <button
            key={e.id}
            type='button'
            role='checkbox'
            aria-checked={on}
            onClick={() => onChange?.(on ? selected.filter((x) => x !== e.id) : [...selected, e.id])}
            className={cn(
              'text-label flex items-center gap-1.5 rounded-input border px-2.5 py-1.5 font-mono transition-colors',
              on ? 'border-primary bg-primary-softer text-ink' : 'border-border-strong bg-card text-ink-3 hover:border-ink-6'
            )}
          >
            <Icon name={on ? 'check_box' : 'check_box_outline_blank'} size={15} className={on ? 'text-primary' : 'text-ink-5'} />
            {e.name}
          </button>
        );
      })}
    </div>
  );
}

export function CredentialPicker({
  value,
  onChange,
  secrets,
  environments,
  label = 'API key',
  idPrefix = 'cred'
}: {
  value: CredentialState;
  onChange: (v: CredentialState) => void;
  secrets: SecretOption[];
  environments: Environment[];
  label?: string;
  idPrefix?: string;
}) {
  const chosen = secrets.find((s) => s.ref === value.credentialRef);
  return (
    <div className='flex flex-col gap-4'>
      <Field
        label={label}
        size='lg'
        aside={<MiniSegmented value={value.mode} onChange={(mode) => onChange({ ...value, mode })} />}
      >
        {value.mode === 'existing' ? (
          <>
            <SelectBox
              id={`${idPrefix}-ref`}
              value={value.credentialRef}
              onChange={(credentialRef) => onChange({ ...value, credentialRef })}
              options={secrets.map((s) => ({ value: s.ref, label: s.ref }))}
              placeholder={secrets.length ? 'Choose an environment secret' : 'No secrets in this project yet'}
              disabled={secrets.length === 0}
              mono
            />
            {chosen ? (
              <div className='flex flex-col gap-2 pt-1'>
                <FieldHelp>Resolved per environment. Where it’s missing, this connection won’t work.</FieldHelp>
                <EnvChecks environments={environments} selected={[]} highlight={chosen.environmentIds} />
              </div>
            ) : (
              <FieldHelp>Secrets come from each environment’s variables. The value never leaves the server.</FieldHelp>
            )}
          </>
        ) : (
          <div className='flex flex-col gap-4'>
            <TextInput
              id={`${idPrefix}-value`}
              type='password'
              autoComplete='off'
              value={value.secretValue}
              onChange={(e) => onChange({ ...value, secretValue: e.target.value })}
              placeholder='Paste the key'
              mono
              spellCheck={false}
            />
            <div className='grid grid-cols-[1fr_auto] items-start gap-3.5'>
              <Field label='Save it as' htmlFor={`${idPrefix}-name`} help='An environment secret. You can reuse it in other connections.'>
                <TextInput
                  id={`${idPrefix}-name`}
                  value={value.secretName}
                  onChange={(e) => onChange({ ...value, secretName: e.target.value.toUpperCase().replace(/[^A-Z0-9_]/g, '_') })}
                  suffix={<span className='font-mono'>secrets.</span>}
                  mono
                  boxClassName='flex-row-reverse justify-end'
                />
              </Field>
            </div>
            <Field label='In these environments'>
              <EnvChecks
                environments={environments}
                selected={value.secretEnvironmentIds}
                onChange={(secretEnvironmentIds) => onChange({ ...value, secretEnvironmentIds })}
              />
            </Field>
          </div>
        )}
      </Field>
    </div>
  );
}

/* ------------------------------------------------------------------------------------------- */

/** Credentials step for language models and rerankers (step 1 of 4). */
export function CredentialsStep({
  providerName,
  description,
  fields,
  needsKey,
  value,
  onChange,
  secrets,
  environments,
  verify,
  verifying,
  verified,
  onVerify
}: {
  providerName: string;
  description?: React.ReactNode;
  fields: VectorDbField[];
  needsKey: boolean;
  value: CredentialState;
  onChange: (v: CredentialState) => void;
  secrets: SecretOption[];
  environments: Environment[];
  /** Last verify result (null before the first try). */
  verify: VerifyCredentialsResult | null;
  verifying: boolean;
  verified: boolean;
  onVerify: () => void;
}) {
  const canVerify = credentialComplete(value, needsKey) && fieldsComplete(fields, value.fields);
  return (
    <>
      <StepHeading
        title={`How should we reach ${providerName}?`}
        description={description ?? 'Use a secret you already have, or paste a key. Nothing is saved until the test passes.'}
      />
      <div className='flex max-w-[566px] flex-col gap-5'>
        <ProviderFieldsForm fields={fields} values={value.fields} onChange={(fieldsV) => onChange({ ...value, fields: fieldsV })} />
        {needsKey && <CredentialPicker value={value} onChange={onChange} secrets={secrets} environments={environments} />}
        <div className='flex items-center gap-3'>
          <SecondaryButton onClick={onVerify} disabled={!canVerify || verifying} icon={verifying ? 'progress_activity' : 'key'}>
            {verifying ? 'Verifying…' : verified ? 'Verify again' : needsKey ? 'Verify key' : 'Check connection'}
          </SecondaryButton>
          {verify &&
            !verifying &&
            (verify.ok ? (
              <span className='text-body text-success-text flex items-center gap-1.5 font-medium'>
                <Icon name='check_circle' size={17} />
                {needsKey ? 'Key verified' : 'Reachable'}
                {verify.keyHint && <span className='text-ink-4 font-mono text-xs font-normal'>{verify.keyHint}</span>}
              </span>
            ) : (
              <span className='text-body text-danger flex items-center gap-1.5'>
                <Icon name='error' size={17} />
                {verify.message ?? 'That didn’t work.'}
              </span>
            ))}
        </div>
      </div>
    </>
  );
}
