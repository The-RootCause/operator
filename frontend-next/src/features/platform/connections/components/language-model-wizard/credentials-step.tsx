'use client';

/**
 * Step 1 — Credentials. Same composition as the shared `CredentialsStep`
 * (provider fields + key picker + Verify), plus support for an OPTIONAL key (`keyRequired: false`,
 * e.g. OpenAI-compatible / Ollama): the key is labelled "optional" and Verify isn't blocked on it.
 */

import { Icon } from '@/components/icons';
import {
  credentialComplete,
  CredentialPicker,
  fieldsComplete,
  ProviderFieldsForm,
  type CredentialState
} from '@/components/platform/connection-wizard/credentials';
import {
  Checkbox,
  FieldHelp,
  StepHeading
} from '@/components/platform/connection-wizard/primitives';
import { SecondaryButton } from '@/components/platform/connection-wizard/wizard-shell';
import type { SecretOption } from '@/features/platform/connections/api/service';
import type { VectorDbField, VerifyCredentialsResult } from '@/features/platform/connections/types';
import type { Environment } from '@/types/platform';
import * as React from 'react';

export function LmCredentialsStep({
  providerName,
  fields,
  needsKey,
  keyRequired,
  keyLabel,
  keyHelp,
  value,
  onChange,
  secrets,
  environments,
  verify,
  verifying,
  verified,
  onVerify,
  legacyKey
}: {
  providerName: string;
  fields: VectorDbField[];
  needsKey: boolean;
  keyRequired: boolean;
  keyLabel: string;
  keyHelp: string | null;
  value: CredentialState;
  onChange: (v: CredentialState) => void;
  secrets: SecretOption[];
  environments: Environment[];
  verify: VerifyCredentialsResult | null;
  verifying: boolean;
  verified: boolean;
  onVerify: () => void;
  /** Manage mode: the connection still uses a LEGACY_API_KEY. */
  legacyKey?: boolean;
}) {
  const [noKeyChosen, setNoKeyChosen] = React.useState(
    () => !keyRequired && needsKey && keyEmpty(value)
  );
  const canVerify =
    (!needsKey || !keyRequired || credentialComplete(value, true)) &&
    fieldsComplete(fields, value.fields);
  return (
    <>
      <StepHeading
        title={`How should we reach ${providerName}?`}
        description={
          needsKey && keyRequired
            ? 'Use a secret you already have, or paste a key. Nothing is saved until the test passes.'
            : needsKey
              ? 'Tell us where it runs. Add a key only if your endpoint asks for one. Nothing is saved until the test passes.'
              : 'Tell us where it runs. Nothing is saved until the test passes.'
        }
      />
      <div className='flex max-w-[566px] flex-col gap-5'>
        <ProviderFieldsForm
          fields={fields}
          values={value.fields}
          onChange={(f) => onChange({ ...value, fields: f })}
        />
        {needsKey && !keyRequired && (
          <div className='text-body flex w-fit items-center gap-2.5'>
            <Checkbox
              checked={noKeyChosen}
              onChange={(v) => {
                setNoKeyChosen(v);
                onChange(
                  v
                    ? { ...value, mode: 'existing', credentialRef: null }
                    : { ...value, mode: 'paste' }
                );
              }}
              label='No key needed'
            />
            No key needed
            <span className='text-ink-4 text-xs'>The endpoint accepts requests without one.</span>
          </div>
        )}
        {legacyKey && (
          <FieldHelp>
            Still uses the old organization API key. Pick an environment secret to move it over.
          </FieldHelp>
        )}
        {needsKey && !(noKeyChosen && !keyRequired) && (
          <div className='flex flex-col gap-1.5'>
            <CredentialPicker
              value={value}
              onChange={onChange}
              secrets={secrets}
              environments={environments}
              label={keyRequired ? keyLabel : `${keyLabel} · optional`}
            />
            {keyHelp && <FieldHelp>{keyHelp}</FieldHelp>}
          </div>
        )}
        <div className='flex items-center gap-3'>
          <SecondaryButton
            onClick={onVerify}
            disabled={!canVerify || verifying}
            icon={verifying ? 'progress_activity' : 'key'}
          >
            {verifying
              ? 'Verifying…'
              : verified
                ? 'Verify again'
                : needsKey && !keyEmpty(value)
                  ? 'Verify key'
                  : 'Check connection'}
          </SecondaryButton>
          {verify &&
            !verifying &&
            (verify.ok ? (
              <span className='text-body text-success-text flex items-center gap-1.5 font-medium'>
                <Icon name='check_circle' size={17} />
                {needsKey && !keyEmpty(value) ? 'Key verified' : 'Reachable'}
                {verify.keyHint && (
                  <span className='text-ink-4 font-mono text-xs font-normal'>{verify.keyHint}</span>
                )}
              </span>
            ) : (
              <span className='text-body text-danger flex min-w-0 items-center gap-1.5'>
                <Icon name='error' size={17} className='shrink-0' />
                <span className='min-w-0'>{verify.message ?? 'That didn’t work.'}</span>
              </span>
            ))}
        </div>
      </div>
    </>
  );
}

/** No key given (optional-key providers): no secret chosen and nothing pasted. */
export function keyEmpty(c: CredentialState) {
  return c.mode === 'existing' ? !c.credentialRef : c.secretValue.trim().length === 0;
}
