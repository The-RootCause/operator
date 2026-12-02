'use client';

/**
 * Step 1 — Credentials. Same anatomy as the shared `CredentialsStep`, plus what the
 * backend's field schema (`GET /rerankers/catalog/{p}/fields`) adds: a provider-specific key label
 * ("Bearer token"), key help, and an OPTIONAL key (Custom endpoint) that must not block Verify.
 */

import { Icon } from '@/components/icons';
import {
  CredentialPicker,
  ProviderFieldsForm,
  credentialComplete,
  fieldsComplete,
  type CredentialState
} from '@/components/platform/connection-wizard/credentials';
import { FieldHelp, StepHeading, WizardCallout } from '@/components/platform/connection-wizard/primitives';
import { SecondaryButton } from '@/components/platform/connection-wizard/wizard-shell';
import type { Environment } from '@/types/platform';
import type { SecretOption } from '../../api/service';
import type { ProviderFieldSchema } from '../../provider-fields';
import type { VerifyCredentialsResult } from '../../types';

/** The user supplied a key (picked a secret, or pasted a value). */
export function credentialProvided(c: CredentialState) {
  return c.mode === 'existing' ? !!c.credentialRef : c.secretValue.trim().length > 0;
}

export function keyOptional(schema: ProviderFieldSchema) {
  return schema.needsKey && schema.keyRequired === false;
}

/** Whether the key part of the request should be sent at all. */
export function sendsKey(schema: ProviderFieldSchema, c: CredentialState) {
  return schema.needsKey && (!keyOptional(schema) || credentialProvided(c));
}

export function credentialsReady(schema: ProviderFieldSchema, c: CredentialState) {
  if (!fieldsComplete(schema.fields, c.fields)) return false;
  if (!schema.needsKey) return true;
  if (keyOptional(schema) && !credentialProvided(c)) return true;
  return credentialComplete(c, true);
}

export function RerankerCredentialsStep({
  providerName,
  schema,
  value,
  onChange,
  secrets,
  environments,
  verify,
  verifying,
  verified,
  onVerify,
  warnings
}: {
  providerName: string;
  schema: ProviderFieldSchema;
  value: CredentialState;
  onChange: (v: CredentialState) => void;
  secrets: SecretOption[];
  environments: Environment[];
  verify: VerifyCredentialsResult | null;
  verifying: boolean;
  verified: boolean;
  onVerify: () => void;
  warnings?: string[];
}) {
  const optional = keyOptional(schema);
  const withKey = sendsKey(schema, value);
  const canVerify = credentialsReady(schema, value);
  const keyLabel = `${schema.keyLabel || 'API key'}${optional ? ' · optional' : ''}`;
  return (
    <>
      <StepHeading
        title={`How should we reach ${providerName}?`}
        description={
          schema.needsKey && schema.keyRequired
            ? 'Use a secret you already have, or paste a key. Nothing is saved until the test passes.'
            : schema.needsKey
              ? 'Tell us where it listens. Add a key only if your endpoint asks for one. Nothing is saved until the test passes.'
              : 'Tell us where it listens. Nothing is saved until the test passes.'
        }
      />
      <div className='flex max-w-[566px] flex-col gap-5'>
        {(warnings ?? []).map((w) => (
          <WizardCallout key={w} tone='warning'>
            {w}
          </WizardCallout>
        ))}
        <ProviderFieldsForm
          idPrefix='rr'
          fields={schema.fields}
          values={value.fields}
          onChange={(fields) => onChange({ ...value, fields })}
        />
        {schema.needsKey && (
          <div className='flex flex-col gap-1.5'>
            <CredentialPicker
              label={keyLabel}
              value={value}
              onChange={onChange}
              secrets={secrets}
              environments={environments}
              idPrefix='rr-cred'
            />
            {schema.keyHelp && <FieldHelp>{schema.keyHelp}</FieldHelp>}
          </div>
        )}
        <div className='flex items-center gap-3'>
          <SecondaryButton onClick={onVerify} disabled={!canVerify || verifying} icon={verifying ? 'progress_activity' : 'key'}>
            {verifying ? 'Verifying…' : verified ? 'Verify again' : withKey ? 'Verify key' : 'Check connection'}
          </SecondaryButton>
          {verify &&
            !verifying &&
            (verify.ok ? (
              <span className='text-body text-success-text flex items-center gap-1.5 font-medium'>
                <Icon name='check_circle' size={17} />
                {withKey ? 'Key verified' : 'Reachable'}
                {verify.keyHint && <span className='text-ink-4 font-mono text-xs font-normal'>{verify.keyHint}</span>}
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
