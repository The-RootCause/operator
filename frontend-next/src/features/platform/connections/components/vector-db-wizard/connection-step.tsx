'use client';

/** Step 1 — Connection (same language as the Index step's fields). */

import { CredentialPicker, ProviderFieldsForm, type CredentialState } from '@/components/platform/connection-wizard/credentials';
import { FieldHelp, StepHeading } from '@/components/platform/connection-wizard/primitives';
import type { Environment } from '@/types/platform';
import type { SecretOption } from '../../api/service';
import type { VectorDbField } from '../../types';

export function ConnectionStep({
  providerLabel,
  fields,
  fieldsLoading,
  fieldsError,
  needsKey,
  keyRequired,
  keyHelp,
  keyLabel,
  keyHint,
  value,
  onChange,
  secrets,
  environments
}: {
  providerLabel: string;
  fields: VectorDbField[];
  fieldsLoading: boolean;
  fieldsError: string | null;
  needsKey: boolean;
  /** False when the key is optional (Qdrant self-hosted): paste nothing to connect without one. */
  keyRequired: boolean;
  keyHelp: string | null;
  keyLabel: string;
  /** Manage mode: last 4 of the stored key, while the ref is unchanged. */
  keyHint: string | null;
  value: CredentialState;
  onChange: (v: CredentialState) => void;
  secrets: SecretOption[];
  environments: Environment[];
}) {
  return (
    <div className='flex max-w-[566px] flex-col gap-5'>
      <StepHeading
        title={`Where is your ${providerLabel}?`}
        description='Point us at it and pick the key to use. The test step checks it in every environment.'
      />
      {fieldsLoading ? (
        <div className='text-body text-ink-4'>Loading connection fields…</div>
      ) : fieldsError ? (
        <FieldHelp tone='danger'>{fieldsError}</FieldHelp>
      ) : (
        <ProviderFieldsForm fields={fields} values={value.fields} onChange={(f) => onChange({ ...value, fields: f })} idPrefix='vdb' />
      )}
      {needsKey && (
        <div className='flex flex-col gap-2'>
          <CredentialPicker value={value} onChange={onChange} secrets={secrets} environments={environments} label={keyLabel} idPrefix='vdb-cred' />
          {!keyRequired && (
            <FieldHelp>
              {keyHelp ? `Optional. ${keyHelp}.`.replace(/\.\.$/, '.') : 'Optional.'} Leave the key empty to connect without one.
            </FieldHelp>
          )}
          {keyHint && <FieldHelp>Current key ends in <span className='font-mono'>{keyHint}</span>.</FieldHelp>}
        </div>
      )}
    </div>
  );
}
