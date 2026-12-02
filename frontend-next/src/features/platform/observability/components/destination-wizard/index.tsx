'use client';

/**
 * Observability destination wizard (contract §6), built on the shared connection-wizard shell:
 * Destination → Credentials → Data → Test. New: `…/projects/<id>/observability/connect/<preset>`;
 * manage: `…/projects/<id>/observability/<destinationId>` (prefilled, Delete in the header). Same
 * footer, leave guard and "nothing is saved until the test passes" rule as the Models & data
 * wizards: Save sends the passing draft-test `testRunId`, and any edit the test covers clears it.
 */

import { providerName } from '@/components/icons/provider-tile';
import {
  SummaryDivider,
  SummaryNote,
  SummaryPanel,
  SummaryRow,
  SummaryRows
} from '@/components/platform/connection-wizard/primitives';
import { useLeaveGuard } from '@/components/platform/connection-wizard/use-leave-guard';
import {
  ConnectionWizardShell,
  PrimaryButton,
  SecondaryButton,
  WizardFooter,
  type WizardStepDef
} from '@/components/platform/connection-wizard/wizard-shell';
import { isTestRequiredError } from '@/features/platform/connections/types';
import { environmentsQueryOptions } from '@/features/platform/environments/api/queries';
import { getFieldError } from '@/lib/platform-api/errors';
import { useQuery } from '@tanstack/react-query';
import { useRouter } from 'next/navigation';
import * as React from 'react';
import { toast } from 'sonner';
import {
  useCreateObservabilityDestination,
  useDeleteObservabilityDestination,
  useDraftTestObservabilityDestination,
  useUpdateObservabilityDestination
} from '../../api/mutations';
import { observabilityDestinationQueryOptions } from '../../api/queries';
import type { ObservabilityPreset } from '../../api/types';
import { CredentialsStep } from './credentials-step';
import { DataStep } from './data-step';
import { DestinationStep } from './destination-step';
import {
  NOTHING_SAVED,
  PROTOCOL_LABEL,
  STEP_CREDENTIALS,
  STEP_DATA,
  STEP_DESTINATION,
  STEP_TEST,
  buildInput,
  credentialErrors,
  defaultEndpointFor,
  destinationErrors,
  errorMessage,
  fromDestination,
  initialState,
  invalidateTest,
  presetFields,
  presetRegions,
  secretProvided,
  stepForField,
  usesFreeHeaders,
  type DestinationWizardState
} from './state';
import { TestStep } from './test-step';

export interface DestinationWizardProps {
  projectId: string;
  preset: ObservabilityPreset;
  destinationId?: string;
  /** `/orgs/{orgId}/projects/{projectId}/observability` — where Cancel / save lands. */
  backHref: string;
}

export function DestinationWizard({ projectId, preset, destinationId, backHref }: DestinationWizardProps) {
  const router = useRouter();
  const manage = !!destinationId;
  const tile = preset.id.toUpperCase();

  const envQ = useQuery(environmentsQueryOptions(projectId));
  const deleteM = useDeleteObservabilityDestination(projectId);
  const detailQ = useQuery({
    ...observabilityDestinationQueryOptions(projectId, destinationId ?? ''),
    enabled: manage && !deleteM.isSuccess
  });
  const environments = React.useMemo(() => envQ.data ?? [], [envQ.data]);

  // ---- state --------------------------------------------------------------------------------
  const [s, setS] = React.useState<DestinationWizardState>(() => initialState(preset));
  const [showErrors, setShowErrors] = React.useState<Record<number, boolean>>({});
  const patch = React.useCallback(
    (p: Partial<DestinationWizardState> | ((s: DestinationWizardState) => Partial<DestinationWizardState>)) =>
      setS((prev) => ({ ...prev, ...(typeof p === 'function' ? p(prev) : p) })),
    []
  );
  /** A user edit: marks dirty; `covered` = the draft test covers it (clears a test result). */
  const edit = React.useCallback(
    (p: Partial<DestinationWizardState> | ((s: DestinationWizardState) => Partial<DestinationWizardState>), covered = true) => {
      setS((prev) => {
        const next = { ...prev, ...(typeof p === 'function' ? p(prev) : p), dirty: true, saveError: null };
        return covered ? { ...next, ...invalidateTest(next) } : next;
      });
    },
    []
  );

  // Manage: prefill once from the saved destination.
  const detailInit = React.useRef(false);
  React.useEffect(() => {
    if (!manage || detailInit.current || !detailQ.data) return;
    detailInit.current = true;
    setS(fromDestination(detailQ.data, preset));
  }, [manage, detailQ.data, preset]);

  const { holder, modal, confirmLeave, release } = useLeaveGuard(s.dirty, 'This destination');

  // ---- mutations ----------------------------------------------------------------------------
  const testM = useDraftTestObservabilityDestination(projectId);
  const createM = useCreateObservabilityDestination(projectId);
  const updateM = useUpdateObservabilityDestination(projectId);
  const saving = createM.isPending || updateM.isPending;

  const name = manage ? (detailQ.data?.name ?? preset.label) : preset.label;
  const destErrors = destinationErrors(s);
  const credErrors = credentialErrors(preset, s);
  const destReady = Object.keys(destErrors).length === 0;
  const credReady = Object.keys(credErrors).length === 0;
  const specs = presetFields(preset);
  const regions = presetRegions(preset);

  const runTest = () => {
    patch({ testError: null });
    testM.mutate(
      { ...buildInput(s, preset), testRunId: null, destinationId: destinationId ?? null },
      {
        onSuccess: (r) => patch((prev) => ({ test: r, testError: null, testNotice: r.ok ? null : prev.testNotice })),
        onError: (e) => {
          const fe = getFieldError(e);
          patch({ test: null, testError: fe ? `${fe.message}` : errorMessage(e, 'The test request failed.') });
        }
      }
    );
  };

  const goTo = (i: number) => {
    patch((prev) => ({ current: i, furthest: Math.max(prev.furthest, i) }));
    // Like the other wizards: entering Test with no result for the current settings runs it.
    if (i === STEP_TEST && !s.test && !testM.isPending) runTest();
  };

  /** Continue from a step: show its errors instead of moving on when it isn't valid. */
  const next = (from: number, ready: boolean) => {
    if (!ready) {
      setShowErrors((prev) => ({ ...prev, [from]: true }));
      return;
    }
    goTo(from + 1);
  };

  const onSave = () => {
    if (!s.test?.ok) {
      patch({ testNotice: 'Run the test once more before saving. We started it for you.' });
      goTo(STEP_TEST);
      return;
    }
    patch({ saveError: null });
    const input = buildInput(s, preset);
    const onSuccess = () => {
      release();
      toast.success(manage ? 'Destination saved' : `${s.name.trim() || preset.label} connected`);
      router.push(backHref);
    };
    const onError = (e: unknown) => {
      if (isTestRequiredError(e)) {
        patch((prev) => ({ current: STEP_TEST, test: null, testError: null, testNotice: e.message, furthest: Math.min(prev.furthest, STEP_TEST) }));
        return;
      }
      const fe = getFieldError(e);
      if (fe) {
        const step = stepForField(fe.field);
        patch({ saveError: fe.message, current: step });
        setShowErrors((prev) => ({ ...prev, [step]: true }));
        toast.error(fe.message);
        return;
      }
      patch({ saveError: errorMessage(e, 'Something went wrong while saving.') });
    };
    if (manage && destinationId) updateM.mutate({ id: destinationId, input }, { onSuccess, onError });
    else createM.mutate(input, { onSuccess, onError });
  };

  const onDelete = () => {
    if (!destinationId) return;
    modal.confirm({
      title: `Delete ${name}?`,
      content: 'Traces stop being exported to it right away, and its stored credentials are discarded. Traces already sent stay with the provider.',
      okText: 'Delete',
      okButtonProps: { danger: true },
      cancelText: 'Keep it',
      width: 420,
      onOk: () =>
        deleteM.mutateAsync(destinationId).then(
          () => {
            release();
            toast.success(`${name} deleted`);
            router.push(backHref);
          },
          (e) => {
            toast.error(errorMessage(e, 'Couldn’t delete it.'));
          }
        )
    });
  };

  // ---- summaries ----------------------------------------------------------------------------
  const done = (i: number) => i !== s.current && i <= s.furthest;
  const regionLabel = regions.find((r) => r.id === s.region)?.label ?? null;
  const envNames =
    s.environmentIds.length === 0
      ? 'Every environment'
      : environments
          .filter((e) => s.environmentIds.includes(e.id))
          .map((e) => e.name)
          .join(', ') || `${s.environmentIds.length} environment${s.environmentIds.length === 1 ? '' : 's'}`;
  const credSummary = usesFreeHeaders(preset)
    ? `${s.headerRows.filter((r) => r.name.trim() && r.action !== 'remove').length} header(s)`
    : specs.filter((f) => (f.kind === 'secret' ? secretProvided(s, f.key) : (s.fields[f.key] ?? '').trim())).length === 0
      ? 'None'
      : 'Set';

  let endpointHost = s.endpoint;
  try {
    endpointHost = new URL(s.endpoint.trim()).host;
  } catch {
    /* keep the raw text */
  }

  const steps: WizardStepDef[] = [
    {
      key: 'destination',
      label: 'Destination',
      sublabel: done(STEP_DESTINATION) ? `${endpointHost}${regionLabel ? ` · ${regionLabel}` : ''}` : 'Endpoint and protocol'
    },
    {
      key: 'credentials',
      label: 'Credentials',
      sublabel: done(STEP_CREDENTIALS) ? (usesFreeHeaders(preset) ? credSummary : credReady ? 'Keys set' : 'Missing a value') : 'Keys and project'
    },
    {
      key: 'data',
      label: 'Data',
      sublabel: done(STEP_DATA) ? `${s.captureContent ? 'With content' : 'Metadata only'} · ${s.environmentIds.length ? `${s.environmentIds.length} env` : 'all envs'}` : 'What gets sent'
    },
    { key: 'test', label: 'Test', sublabel: s.test?.ok ? `Passed · ${s.test.latencyMs} ms` : 'Send a test span' }
  ];

  const side = (
    <SummaryPanel title='This destination'>
      <SummaryRows>
        <SummaryRow label='Provider'>{preset.label}</SummaryRow>
        <SummaryRow label='Endpoint' mono>
          <span title={s.endpoint}>{endpointHost || '—'}</span>
        </SummaryRow>
        {regionLabel && <SummaryRow label='Region'>{regionLabel}</SummaryRow>}
        <SummaryRow label='Protocol'>{PROTOCOL_LABEL[s.protocol] ?? s.protocol}</SummaryRow>
        {specs
          .filter((f) => f.kind !== 'secret' && (s.fields[f.key] ?? '').trim() && !f.options)
          .map((f) => (
            <SummaryRow key={f.key} label={f.label} mono>
              {s.fields[f.key]}
            </SummaryRow>
          ))}
        {specs
          .filter((f) => f.kind === 'secret')
          .map((f) => (
            <SummaryRow key={f.key} label={f.label} tone={secretProvided(s, f.key) ? 'secret' : 'muted'}>
              {secretProvided(s, f.key) ? ((s.fields[f.key] ?? '').trim() ? 'New value' : 'Set') : f.required ? 'Not set' : 'None'}
            </SummaryRow>
          ))}
        {usesFreeHeaders(preset) && <SummaryRow label='Headers'>{credSummary}</SummaryRow>}
      </SummaryRows>
      <SummaryDivider />
      <SummaryRows>
        <SummaryRow label='Content'>{s.captureContent ? 'Captured' : 'Metadata only'}</SummaryRow>
        <SummaryRow label='Environments'>
          <span title={envNames}>{envNames}</span>
        </SummaryRow>
        <SummaryRow label='Test' tone={s.test ? (s.test.ok ? undefined : 'danger') : 'muted'}>
          {s.test ? (s.test.ok ? `Passed · ${s.test.latencyMs} ms` : 'Failed') : 'Not run'}
        </SummaryRow>
      </SummaryRows>
      <SummaryNote icon='lock'>Credentials are stored encrypted on this destination and never shown again.</SummaryNote>
      {s.saveError && (
        <SummaryNote icon='error' tone='danger'>
          {s.saveError}
        </SummaryNote>
      )}
    </SummaryPanel>
  );

  // ---- steps --------------------------------------------------------------------------------
  let main: React.ReactNode;
  let footer: React.ReactNode;
  const back = () => goTo(s.current - 1);

  if (manage && detailQ.isLoading) {
    main = <div className='text-body text-ink-4'>Loading this destination…</div>;
    footer = <WizardFooter primary={<PrimaryButton disabled>Continue</PrimaryButton>} />;
  } else if (manage && detailQ.error) {
    main = <div className='text-body text-danger'>{errorMessage(detailQ.error, 'Couldn’t load this destination.')}</div>;
    footer = <WizardFooter primary={<PrimaryButton disabled>Continue</PrimaryButton>} />;
  } else if (s.current === STEP_DESTINATION) {
    main = (
      <DestinationStep
        preset={preset}
        name={s.name}
        onName={(v) => edit({ name: v }, false)}
        endpoint={s.endpoint}
        onEndpoint={(v) => edit({ endpoint: v })}
        region={s.region}
        onRegion={(id) => edit({ region: id, endpoint: defaultEndpointFor(preset, id) })}
        protocol={s.protocol}
        onProtocol={(p) => edit({ protocol: p })}
        errors={destErrors}
        showErrors={!!showErrors[STEP_DESTINATION]}
      />
    );
    footer = (
      <WizardFooter
        hint={NOTHING_SAVED}
        primary={<PrimaryButton onClick={() => next(STEP_DESTINATION, destReady)}>Continue to credentials</PrimaryButton>}
      />
    );
  } else if (s.current === STEP_CREDENTIALS) {
    main = (
      <CredentialsStep
        preset={preset}
        fields={s.fields}
        onField={(key, value) => edit((prev) => ({ fields: { ...prev.fields, [key]: value } }))}
        secretsSet={s.secretsSet}
        replacing={s.replacing}
        onReplace={(key, replace) =>
          edit((prev) => ({
            replacing: replace ? [...prev.replacing, key] : prev.replacing.filter((k) => k !== key),
            fields: replace ? prev.fields : { ...prev.fields, [key]: '' }
          }))
        }
        headerRows={s.headerRows}
        onHeaderRows={(rows) => edit({ headerRows: rows })}
        errors={credErrors}
        showErrors={!!showErrors[STEP_CREDENTIALS]}
        manage={manage}
      />
    );
    footer = (
      <WizardFooter
        onBack={back}
        hint={NOTHING_SAVED}
        primary={<PrimaryButton onClick={() => next(STEP_CREDENTIALS, credReady)}>Continue to data</PrimaryButton>}
      />
    );
  } else if (s.current === STEP_DATA) {
    main = (
      <DataStep
        presetLabel={preset.label}
        captureContent={s.captureContent}
        onCaptureContent={(v) => edit({ captureContent: v }, false)}
        environments={environments}
        environmentIds={s.environmentIds}
        onEnvironmentIds={(ids) => edit({ environmentIds: ids }, false)}
      />
    );
    footer = (
      <WizardFooter onBack={back} hint={NOTHING_SAVED} primary={<PrimaryButton onClick={() => goTo(STEP_TEST)}>Continue to test</PrimaryButton>} />
    );
  } else {
    main = (
      <TestStep
        presetLabel={preset.label}
        endpoint={s.endpoint}
        result={s.test}
        running={testM.isPending}
        error={s.testError}
        notice={s.testNotice}
        onRunAgain={() => {
          patch({ testNotice: null });
          runTest();
        }}
        onFix={(step) => goTo(step)}
      />
    );
    footer = (
      <WizardFooter
        onBack={back}
        hint={s.test?.ok ? undefined : NOTHING_SAVED}
        secondary={
          <SecondaryButton
            size='lg'
            icon='replay'
            disabled={testM.isPending}
            onClick={() => {
              patch({ testNotice: null });
              runTest();
            }}
          >
            Run again
          </SecondaryButton>
        }
        primary={
          <PrimaryButton onClick={onSave} loading={saving} disabled={!s.test?.ok || testM.isPending} icon='check'>
            {manage ? 'Save changes' : 'Save destination'}
          </PrimaryButton>
        }
      />
    );
  }

  return (
    <>
      {holder}
      <ConnectionWizardShell
        provider={tile}
        title={manage ? name : `Connect ${preset.label || providerName(tile)}`}
        typeLabel='Observability'
        steps={steps}
        current={s.current}
        furthest={s.furthest}
        onStepSelect={(i) => goTo(i)}
        onExit={() => confirmLeave(backHref)}
        backAriaLabel='Back to Observability'
        summaryTitle='Destination summary'
        sidePanel={side}
        footer={footer}
        headerExtra={
          manage ? (
            <SecondaryButton tone='danger' size='md' icon='delete' onClick={onDelete} disabled={deleteM.isPending}>
              Delete
            </SecondaryButton>
          ) : undefined
        }
      >
        {main}
      </ConnectionWizardShell>
    </>
  );
}

