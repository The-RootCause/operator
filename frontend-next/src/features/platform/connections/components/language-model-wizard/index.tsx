'use client';

/**
 * Language-model connection wizard (contract §1). Credentials → Models → Test → Environments. One draft object holds
 * every choice across steps; nothing is saved until the draft test passes (`testRunId` on save).
 * Manage mode (`connectionId`) loads the saved connection, opens with every step reachable, and
 * saves with PUT.
 */

import { WizardCallout } from '@/components/platform/connection-wizard/primitives';
import {
  ConnectionWizardShell,
  PrimaryButton,
  SecondaryButton,
  WizardFooter,
  type WizardStepDef
} from '@/components/platform/connection-wizard/wizard-shell';
import { TYPE_LABELS } from '@/features/platform/connections/types';
import * as React from 'react';
import type { ConnectionWizardProps } from '../wizard-props';
import { LmCredentialsStep } from './credentials-step';
import { EnvironmentsStep } from './environments-step';
import { errorMessage } from './errors';
import { ModelsStep } from './models-step';
import { LanguageModelSidePanel } from './side-panel';
import { credentialKey } from './state';
import { TestStep } from './test-step';
import { useLanguageModelWizard } from './use-language-model-wizard';

export { errorMessage, testErrorMessage } from './errors';

const STEP_DESCRIPTIONS = [
  'Key and endpoint',
  'Choose, set defaults',
  'Live prompt and checks',
  'Where it’s available'
];
const HINT_UNSAVED = 'Nothing is saved until the test passes';

export function LanguageModelWizard({
  projectId,
  orgId,
  provider,
  connectionId,
  backHref
}: ConnectionWizardProps) {
  const {
    manage,
    envQ,
    deleteM,
    detailQ,
    environments,
    secrets,
    mainAgent,
    schema,
    name,
    fallbacks,
    draft,
    setDraft,
    step,
    setStep,
    discoverError,
    saveError,
    inUseError,
    deleteError,
    testError,
    verifyM,
    discoverM,
    testM,
    saveM,
    holder,
    confirmLeave,
    update,
    list,
    verified,
    passed,
    hash,
    total,
    hasChat,
    reach,
    keyGiven,
    credentialRef,
    secretName,
    keyEnvIds,
    missingKeyEnvs,
    fallbackName,
    otherDefaults,
    go,
    onVerify,
    onRunTest,
    onSave,
    onDelete,
    setModels,
    setLimits,
    enabledModels
  } = useLanguageModelWizard({ projectId, provider, connectionId, backHref });

  // ---- stepper --------------------------------------------------------------------------------
  const completed = (i: number) => i !== step && i <= reach;
  const defChat = enabledModels.find((m) => m.role === 'DEFAULT_CHAT')?.id;
  const envOnCount = environments.filter((e) => draft?.envs[e.id]).length;
  const steps: WizardStepDef[] = [
    {
      key: 'credentials',
      label: 'Credentials',
      sublabel:
        completed(0) && verified && discoverError
          ? 'Couldn’t list models'
          : completed(0) && verified
            ? keyGiven
              ? `Key verified${draft?.verify?.keyHint ? ` · ${draft.verify.keyHint}` : ''}`
              : 'Endpoint reachable'
            : schema.keyRequired
              ? STEP_DESCRIPTIONS[0]
              : 'Where it runs, key if needed'
    },
    {
      key: 'models',
      label: 'Models',
      sublabel: completed(1)
        ? `${enabledModels.length} on${defChat ? ` · ${defChat} default` : ''}`
        : STEP_DESCRIPTIONS[1]
    },
    {
      key: 'test',
      label: 'Test',
      sublabel:
        completed(2) && draft?.test && passed
          ? `${draft.test.checksPassed} of ${draft.test.checksTotal} checks passed`
          : completed(2)
            ? 'Run again before saving'
            : STEP_DESCRIPTIONS[2]
    },
    {
      key: 'environments',
      label: 'Environments',
      sublabel: completed(3) ? `${envOnCount} of ${environments.length} on` : STEP_DESCRIPTIONS[3]
    }
  ];

  // ---- render ---------------------------------------------------------------------------------
  const loadError = (manage && detailQ.error) || envQ.error;
  let body: React.ReactNode;
  let footer: React.ReactNode;
  if (!draft) {
    body = loadError ? (
      <WizardCallout tone='danger' title='Couldn’t load this connection'>
        {errorMessage(loadError)}
      </WizardCallout>
    ) : (
      <div className='text-body text-ink-4'>Loading…</div>
    );
    footer = <WizardFooter primary={<PrimaryButton disabled>Continue to models</PrimaryButton>} />;
  } else if (step === 0) {
    body = (
      <>
        <LmCredentialsStep
          providerName={name}
          fields={schema.fields}
          needsKey={schema.needsKey}
          keyRequired={schema.keyRequired}
          keyLabel={schema.keyLabel}
          keyHelp={schema.keyHelp}
          value={draft.cred}
          onChange={(cred) => update((d) => ({ ...d, cred }))}
          secrets={secrets}
          environments={environments}
          // The latest discover result wins: a success badge ("Reachable") above "Couldn't reach
          // localhost:11434" contradicted itself, so a failed listing hides it (the callout says why).
          verify={
            draft.verifiedFor === credentialKey(draft.cred) && !(discoverError && draft.verify?.ok)
              ? draft.verify
              : null
          }
          verifying={verifyM.isPending}
          verified={verified}
          legacyKey={
            detailQ.data?.credentialMode === 'LEGACY_API_KEY' &&
            draft.cred.credentialRef === detailQ.data.credentialRef
          }
          onVerify={onVerify}
        />
        {discoverError && (
          <WizardCallout
            tone='danger'
            title={
              keyGiven
                ? 'Couldn’t list the models this key can reach'
                : 'Couldn’t list the models this endpoint serves'
            }
          >
            {discoverError}
          </WizardCallout>
        )}
      </>
    );
    footer = (
      <WizardFooter
        hint={HINT_UNSAVED}
        primary={
          <PrimaryButton
            onClick={() => go(1)}
            disabled={!verified || !list}
            loading={discoverM.isPending}
          >
            Continue to models
          </PrimaryButton>
        }
      />
    );
  } else if (step === 1) {
    body = (
      <ModelsStep
        provider={provider}
        list={list ?? []}
        total={total}
        models={draft.models}
        onModelsChange={setModels}
        limits={draft.limits}
        onLimitsChange={setLimits}
        fallbackId={draft.fallbackId}
        onFallbackChange={(fallbackId) => update((d) => ({ ...d, fallbackId }))}
        fallbacks={fallbacks}
        keyless={!keyGiven}
        otherDefaults={otherDefaults}
      />
    );
    body = (
      <>
        {body}
        {inUseError && (
          <WizardCallout tone='danger' title='Still in use'>
            {inUseError}
          </WizardCallout>
        )}
        {discoverError && (
          <WizardCallout tone='warning' title='Couldn’t refresh the model list'>
            {discoverError} Showing the models saved on this connection; you can still change them,
            the limits and the fallback.
          </WizardCallout>
        )}
      </>
    );
    footer = (
      <WizardFooter
        onBack={() => setStep(0)}
        hint={hasChat ? HINT_UNSAVED : 'Turn on at least one chat model'}
        primary={
          <PrimaryButton onClick={() => go(2)} disabled={!hasChat}>
            Continue to test
          </PrimaryButton>
        }
      />
    );
  } else if (step === 2) {
    body = (
      <TestStep
        agentName={mainAgent?.name ?? null}
        prompt={draft.prompt}
        onPromptChange={(prompt) => update((d) => ({ ...d, prompt }))}
        onRun={onRunTest}
        running={testM.isPending}
        result={draft.test}
        stale={!!draft.test && draft.testedFor !== hash}
        error={testM.isPending ? null : testError}
        notice={draft.testRequired}
        provider={provider}
      />
    );
    const cost = draft.test?.estimatedCostUsd;
    footer = (
      <WizardFooter
        onBack={() => setStep(1)}
        hint={
          cost != null && !testM.isPending
            ? `Test cost about $${cost < 0.01 ? cost.toFixed(3) : cost.toFixed(2)}`
            : undefined
        }
        primary={
          <PrimaryButton
            onClick={() => {
              setDraft((d) => (d ? { ...d, testRequired: null } : d));
              go(3);
            }}
            disabled={!passed || testM.isPending}
          >
            Continue to environments
          </PrimaryButton>
        }
      />
    );
  } else {
    body = (
      <>
        <EnvironmentsStep
          orgId={orgId}
          projectId={projectId}
          name={draft.name}
          onNameChange={(v) => update((d) => ({ ...d, name: v }))}
          environments={environments}
          enabled={draft.envs}
          onToggle={(id, on) => update((d) => ({ ...d, envs: { ...d.envs, [id]: on } }))}
          secretName={secretName}
          keyEnvIds={keyEnvIds}
          status={detailQ.data?.environmentStatus ?? null}
        />
        {saveError && (
          <WizardCallout tone='danger' title='Couldn’t save'>
            {saveError}
          </WizardCallout>
        )}
      </>
    );
    footer = (
      <WizardFooter
        onBack={() => setStep(2)}
        hint={envOnCount ? 'Saved to all on environments' : 'Turn on at least one environment'}
        primary={
          <PrimaryButton
            onClick={onSave}
            loading={saveM.isPending}
            disabled={!draft.name.trim() || envOnCount === 0}
            icon='check'
          >
            {manage ? 'Save changes' : 'Save connection'}
          </PrimaryButton>
        }
      />
    );
  }

  const sidePanel =
    draft && step !== 2 ? (
      <LanguageModelSidePanel
        draft={draft}
        step={step}
        credentialRef={credentialRef}
        needsKey={keyGiven}
        list={list ?? []}
        total={total}
        fallbackName={fallbackName}
        environments={environments}
        missingKeyEnvs={missingKeyEnvs}
        secretName={secretName}
      />
    ) : undefined;

  return (
    <>
      {holder}
      <ConnectionWizardShell
        provider={provider}
        title={manage ? (draft?.name ?? detailQ.data?.name ?? name) : `Connect ${name}`}
        typeLabel={TYPE_LABELS.LANGUAGE_MODEL}
        steps={steps}
        current={step}
        furthest={reach}
        onStepSelect={(i) => setStep(i)}
        onExit={() => confirmLeave(backHref)}
        sidePanel={sidePanel}
        footer={footer}
        headerExtra={
          manage ? (
            <SecondaryButton
              tone='danger'
              size='md'
              icon='delete'
              onClick={() => void onDelete()}
              disabled={deleteM.isPending}
            >
              Delete
            </SecondaryButton>
          ) : undefined
        }
      >
        {deleteError && (
          <WizardCallout tone='danger' title='Couldn’t delete this connection'>
            {deleteError}
          </WizardCallout>
        )}
        {body}
      </ConnectionWizardShell>
    </>
  );
}
