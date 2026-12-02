'use client';

/**
 * Step 1 — Destination: name, endpoint (prefilled from the preset / region, editable, e.g. a
 * self-hosted Phoenix), region where the vendor has one, protocol (only what the backend accepts
 * for the preset).
 */

import { Field, Segmented, StepHeading, TextInput, WizardCallout } from '@/components/platform/connection-wizard/primitives';
import type { ObservabilityPreset, OtlpProtocol } from '../../api/types';
import { PROTOCOL_LABEL, defaultEndpointFor, endpointHint, presetRegions } from './state';

export function DestinationStep({
  preset,
  name,
  onName,
  endpoint,
  onEndpoint,
  region,
  onRegion,
  protocol,
  onProtocol,
  errors,
  showErrors
}: {
  preset: ObservabilityPreset;
  name: string;
  onName: (v: string) => void;
  endpoint: string;
  onEndpoint: (v: string) => void;
  region: string | null;
  onRegion: (id: string) => void;
  protocol: OtlpProtocol;
  onProtocol: (p: OtlpProtocol) => void;
  errors: Record<string, string>;
  /** Show blocking errors (after a Continue attempt, or once a field was touched). */
  showErrors: boolean;
}) {
  const regions = presetRegions(preset);
  const protocols = preset.supportedProtocols?.length ? preset.supportedProtocols : [preset.defaultProtocol];
  const defaultEndpoint = defaultEndpointFor(preset, region);
  const hint = endpointHint(endpoint, protocol);
  const isDefault = endpoint.trim() === defaultEndpoint;
  return (
    <>
      <StepHeading
        title={`Where should traces go?`}
        description={`We prefilled ${preset.label}'s endpoint. Change it for a self-hosted or regional instance.`}
      />
      <div className='flex max-w-[566px] flex-col gap-5'>
        <Field label='Name' htmlFor='obs-name' error={showErrors ? errors.name : undefined} help='Shown in the destinations list.'>
          <TextInput id='obs-name' value={name} onChange={(e) => onName(e.target.value)} invalid={showErrors && !!errors.name} maxLength={128} />
        </Field>

        {regions.length > 0 && (
          <Field label='Region' help={`Which ${preset.label} region your account lives in. Sets the endpoint below.`}>
            <Segmented
              value={region ?? regions[0].id}
              onChange={onRegion}
              options={regions.map((r) => ({ value: r.id, label: r.label }))}
            />
          </Field>
        )}

        <Field
          label='Endpoint'
          htmlFor='obs-endpoint'
          aside={
            !isDefault ? (
              <button type='button' onClick={() => onEndpoint(defaultEndpoint)} className='text-meta text-primary font-medium hover:underline'>
                Use default
              </button>
            ) : undefined
          }
          error={showErrors ? errors.endpoint : undefined}
          help={hint ?? (protocol === 'grpc' ? 'gRPC: scheme://host:port (usually port 4317), no path.' : 'The full OTLP/HTTP traces URL.')}
        >
          <TextInput
            id='obs-endpoint'
            mono
            inputMode='url'
            spellCheck={false}
            autoComplete='off'
            value={endpoint}
            onChange={(e) => onEndpoint(e.target.value)}
            placeholder={defaultEndpoint}
            invalid={showErrors && !!errors.endpoint}
          />
        </Field>

        <Field
          label='Protocol'
          help={
            protocols.length === 1
              ? `${preset.label} only accepts ${PROTOCOL_LABEL[protocols[0]] ?? protocols[0]}.`
              : 'HTTP/protobuf works almost everywhere; gRPC needs an OTLP/gRPC receiver (port 4317).'
          }
        >
          <Segmented
            value={protocol}
            onChange={onProtocol}
            options={(['http/protobuf', 'grpc'] as OtlpProtocol[]).map((p) => ({
              value: p,
              label: PROTOCOL_LABEL[p],
              disabled: !protocols.includes(p)
            }))}
          />
        </Field>

        {/^https?:\/\/(localhost|127\.|0\.0\.0\.0)/.test(endpoint.trim()) && (
          <WizardCallout tone='neutral' title='Reached from the backend, not your browser'>
            “localhost” here is the backend server itself. In Docker Compose, use the collector’s service name instead
            (for example http://phoenix:6006/v1/traces). Private addresses also need
            PLATFORM_OBSERVABILITY_ALLOW_PRIVATE_TARGETS=true on the backend.
          </WizardCallout>
        )}
      </div>
    </>
  );
}
