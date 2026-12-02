'use client';

/**
 * Reranker connection wizard (contract §2):
 * Credentials → Ranking → Test → Attach.
 * New: `…/models/connect/reranker/<provider>`; manage: `…/models/connections/<id>`.
 */

import { providerName } from '@/components/icons/provider-tile';
import {
  credentialBody,
  credentialRefOf,
  emptyCredentialState,
  type CredentialState
} from '@/components/platform/connection-wizard/credentials';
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
import { environmentsQueryOptions } from '@/features/platform/environments/api/queries';
import { useQuery } from '@tanstack/react-query';
import { toast } from 'sonner';
import { useRouter } from 'next/navigation';
import * as React from 'react';
import { useDeleteReranker, useSaveReranker, useTestReranker, useVerifyRerankerCredentials } from '../../api/mutations';
import {
  connectionCatalogQueryOptions,
  knowledgeBaseOptionsQueryOptions,
  providerSchemaQueryOptions,
  rerankerModelsQueryOptions,
  rerankerQueryOptions,
  secretOptionsQueryOptions
} from '../../api/queries';
import { fallbackProviderFields, type ProviderFieldSchema } from '../../provider-fields';
import { TYPE_LABELS, isTestRequiredError, type RerankerDetail } from '../../types';
import type { ConnectionWizardProps } from '../wizard-props';
import { AttachStep } from './attach-step';
import { RerankerCredentialsStep, credentialsReady, keyOptional, sendsKey } from './credentials-step';
import { RankingStep } from './ranking-step';
import {
  STEP_ATTACH,
  STEP_CREDENTIALS,
  STEP_RANKING,
  STEP_TEST,
  buildPayload,
  errorMessage,
  extraFields,
  initialState,
  invalidateTest,
  rankingNumbers,
  type RerankerWizardState
} from './state';
import { TestStep } from './test-step';

const NOTHING_SAVED = 'Nothing is saved until the test passes';

export function RerankerWizard({ projectId, provider, connectionId, backHref }: ConnectionWizardProps) {
  const router = useRouter();
  const manage = !!connectionId;

  // ---- lookups ------------------------------------------------------------------------------
  const catalogQ = useQuery(connectionCatalogQueryOptions(projectId, 'RERANKER'));
  const envQ = useQuery(environmentsQueryOptions(projectId));
  const secretsQ = useQuery(secretOptionsQueryOptions(projectId));
  const modelsQ = useQuery(rerankerModelsQueryOptions(provider));
  const kbQ = useQuery(knowledgeBaseOptionsQueryOptions(projectId));
  // Declared before the detail query so a finished delete turns it off (no refetch of a 404).
  const deleteM = useDeleteReranker();
  const detailQ = useQuery({ ...rerankerQueryOptions(connectionId ?? ''), enabled: manage && !deleteM.isSuccess });

  const entry = catalogQ.data?.find((c) => c.provider === provider) ?? null;
  const displayName = entry?.name ?? providerName(provider);
  // Field schema from the backend (`GET /rerankers/catalog/{p}/fields`); provider-fields.ts fallback meanwhile.
  const schemaQ = useQuery(providerSchemaQueryOptions(projectId, 'RERANKER', provider));
  const schema: ProviderFieldSchema = React.useMemo(
    () => schemaQ.data ?? fallbackProviderFields('RERANKER', provider),
    [schemaQ.data, provider]
  );
  const environments = React.useMemo(() => envQ.data ?? [], [envQ.data]);
  const kbOptions = React.useMemo(() => kbQ.data ?? [], [kbQ.data]);
  const allKbIds = React.useMemo(() => kbOptions.map((k) => k.id), [kbOptions]);
  const models = React.useMemo(() => modelsQ.data ?? [], [modelsQ.data]);

  // ---- state --------------------------------------------------------------------------------
  const [s, setS] = React.useState<RerankerWizardState>(() =>
    initialState(emptyCredentialState(fallbackProviderFields('RERANKER', provider).suggestedSecretName, []))
  );
  const patch = React.useCallback((p: Partial<RerankerWizardState> | ((s: RerankerWizardState) => Partial<RerankerWizardState>)) => {
    setS((prev) => ({ ...prev, ...(typeof p === 'function' ? p(prev) : p) }));
  }, []);
  /** A user edit: marks dirty; `covered` = the draft test covered it (invalidates a passed test). */
  const edit = React.useCallback(
    (p: Partial<RerankerWizardState> | ((s: RerankerWizardState) => Partial<RerankerWizardState>), covered = true) => {
      setS((prev) => {
        const next = { ...prev, ...(typeof p === 'function' ? p(prev) : p), dirty: true, saveError: null };
        return covered ? { ...next, ...invalidateTest(next) } : next;
      });
    },
    []
  );

  // New: default credential (existing `secrets.<SUGGESTED>` if the project has it, else paste into all envs).
  const credInit = React.useRef(false);
  React.useEffect(() => {
    if (manage || credInit.current || !envQ.data || !secretsQ.data) return;
    credInit.current = true;
    const ref = `secrets.${schema.suggestedSecretName}`;
    const has = secretsQ.data.some((x) => x.ref === ref);
    patch((prev) => ({
      cred: {
        ...prev.cred,
        mode: has ? 'existing' : 'paste',
        credentialRef: has ? ref : null,
        secretEnvironmentIds: envQ.data.map((e) => e.id)
      }
    }));
  }, [manage, envQ.data, secretsQ.data, schema.suggestedSecretName, patch]);

  // Manage: prefill from the detail once.
  const detailInit = React.useRef(false);
  React.useEffect(() => {
    const d: RerankerDetail | undefined = detailQ.data;
    if (!manage || detailInit.current || !d) return;
    detailInit.current = true;
    const extra = d.extra ?? {};
    const cred: CredentialState = {
      ...emptyCredentialState(schema.suggestedSecretName, environments.map((e) => e.id)),
      mode: d.credentialRef ? 'existing' : 'paste',
      credentialRef: d.credentialRef,
      fields: { ...extra, ...(d.baseUrl ? { baseUrl: d.baseUrl } : {}) }
    };
    patch({
      cred,
      verified: true,
      storedKeyHint: d.keyHint,
      model: d.model,
      candidates: String(d.candidates),
      keepTop: String(d.keepTop),
      // No saved cutoff means none: show 0.00 rather than crash the Ranking step on null.toFixed.
      minScore: d.minScore ?? 0,
      attach: d.attachKnowledgeBaseIds,
      furthest: STEP_ATTACH
    });
  }, [manage, detailQ.data, environments, schema.suggestedSecretName, patch]);

  // Defaults derived at render: model = first card, KB = first option (until the user picks).
  const v: RerankerWizardState = {
    ...s,
    model: s.model ?? (manage && !detailQ.data ? null : (models[0]?.id ?? null)),
    knowledgeBaseId: s.knowledgeBaseId ?? kbOptions[0]?.id ?? null,
    // Only values for keys in the provider's schema are sent (the backend 400s on unknown config keys).
    cred: { ...s.cred, fields: Object.fromEntries(Object.entries(s.cred.fields).filter(([k]) => schema.fields.some((f) => f.key === k))) }
  };

  const { holder, modal, confirmLeave, release } = useLeaveGuard(s.dirty);

  // ---- mutations ----------------------------------------------------------------------------
  const verifyM = useVerifyRerankerCredentials(projectId);
  const testM = useTestReranker(projectId);
  const saveM = useSaveReranker(projectId, connectionId);

  const name = manage ? (detailQ.data?.name ?? displayName) : displayName;
  const numbers = rankingNumbers(v);
  const withKey = sendsKey(schema, s.cred);
  const credReady = credentialsReady(schema, s.cred);
  const rankingReady = !!v.model && numbers.valid;
  const keyHint = s.verify?.keyHint ?? s.storedKeyHint;
  const credRef = withKey ? credentialRefOf(s.cred) : null;
  const searchKb = kbOptions.find((k) => k.id === v.knowledgeBaseId) ?? kbOptions[0];
  const searchSource = searchKb?.vectorDatabaseName ?? 'Built-in pgvector';
  const selectedKbs = s.attach ?? allKbIds;

  const onVerify = () => {
    const c = credentialBody(v.cred);
    verifyM.mutate(
      {
        provider,
        ...(withKey ? { ...c, credentialRef: c.credentialRef ?? undefined } : {}),
        baseUrl: v.cred.fields.baseUrl?.trim() || undefined,
        ...extraFields(v.cred.fields),
        // The key is checked by scoring one pair with this model (blank → the provider's default).
        model: v.model
      },
      {
        onSuccess: (r) => patch({ verify: r, verified: r.ok, keyRejected: !r.ok }),
        // A failed request (not a rejected key) doesn't block: the Test step checks the key for real.
        onError: (e) =>
          patch({ verify: { ok: false, keyHint: null, message: errorMessage(e, 'Couldn’t reach the provider.') }, verified: false, keyRejected: false })
      }
    );
  };

  const runTest = () => {
    if (!v.knowledgeBaseId || !v.question.trim()) return;
    patch({ testError: null });
    testM.mutate(
      {
        ...buildPayload(v, provider, name, withKey, allKbIds),
        testRunId: null,
        question: v.question.trim(),
        knowledgeBaseId: v.knowledgeBaseId
      },
      {
        onSuccess: (r) => patch((prev) => ({ test: r, testError: null, testNotice: r.passed ? null : prev.testNotice })),
        onError: (e) => patch({ test: null, testError: errorMessage(e, 'The test request failed.') })
      }
    );
  };

  const questionRef = React.useRef<HTMLInputElement>(null);

  const goTo = (i: number) => {
    patch((prev) => ({ current: i, furthest: Math.max(prev.furthest, i) }));
    // The Test step runs automatically on entry when there's no result for the current settings.
    if (i === STEP_TEST && !s.test && !testM.isPending) runTest();
  };

  const onSave = () => {
    if (!s.test?.passed) {
      patch({ testNotice: 'Run the test once more before saving. We started it for you.' });
      goTo(STEP_TEST);
      return;
    }
    patch({ saveError: null });
    saveM.mutate(buildPayload(v, provider, name, withKey, allKbIds), {
      onSuccess: () => {
        release();
        toast.success(manage ? 'Reranker saved' : `${name} connected`);
        router.push(backHref);
      },
      onError: (e) => {
        if (isTestRequiredError(e)) {
          patch((prev) => ({
            current: STEP_TEST,
            test: null,
            testError: null,
            testNotice: e.message,
            furthest: Math.min(prev.furthest, STEP_TEST)
          }));
        } else patch({ saveError: errorMessage(e, 'Something went wrong while saving.') });
      }
    });
  };

  const onDelete = () => {
    if (!connectionId) return;
    modal.confirm({
      title: `Delete ${name}?`,
      content: 'Knowledge bases that use it go back to plain vector order. This can’t be undone.',
      okText: 'Delete',
      okButtonProps: { danger: true },
      cancelText: 'Keep it',
      width: 420,
      onOk: () =>
        deleteM.mutateAsync(connectionId).then(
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

  // ---- steps --------------------------------------------------------------------------------
  const done = (i: number) => i !== s.current && i <= s.furthest;
  const steps: WizardStepDef[] = [
    {
      key: 'credentials',
      label: 'Credentials',
      sublabel: done(STEP_CREDENTIALS)
        ? !s.verified
          ? withKey
            ? 'Key set · not verified'
            : 'Endpoint set'
          : withKey
            ? `Key verified${keyHint ? ` · ${keyHint}` : ''}`
            : 'Endpoint reachable'
        : schema.needsKey
          ? schema.keyLabel || 'API key'
          : 'Endpoint'
    },
    {
      key: 'ranking',
      label: 'Ranking',
      sublabel: done(STEP_RANKING) && v.model ? `${v.model} · top ${s.keepTop}` : 'Model, how many to keep'
    },
    { key: 'test', label: 'Test', sublabel: 'Before and after ranking' },
    {
      key: 'attach',
      label: 'Attach',
      sublabel: done(STEP_ATTACH)
        ? `${selectedKbs.length} knowledge base${selectedKbs.length === 1 ? '' : 's'}`
        : 'Pick knowledge bases'
    }
  ];

  const summaryRows = (
    <SummaryRows>
      {schema.needsKey && (
        <SummaryRow label='Key' tone={credRef ? 'secret' : 'muted'}>
          {credRef ?? (keyOptional(schema) ? 'None' : 'Not set')}
        </SummaryRow>
      )}
      {schema.fields
        .filter((f) => s.cred.fields[f.key])
        .map((f) => (
          <SummaryRow key={f.key} label={f.label} mono>
            {s.cred.fields[f.key]}
          </SummaryRow>
        ))}
      {s.current >= STEP_RANKING && (
        <>
          <SummaryRow label='Model' mono>
            {v.model ?? '—'}
          </SummaryRow>
          <SummaryRow label='Scores'>
            {s.candidates || '–'} → keeps {s.keepTop || '–'}
          </SummaryRow>
          <SummaryRow label='Search source'>{searchSource}</SummaryRow>
        </>
      )}
    </SummaryRows>
  );

  let main: React.ReactNode;
  let side: React.ReactNode = null;
  let footer: React.ReactNode;
  const back = () => goTo(s.current - 1);

  if (manage && detailQ.isLoading) {
    main = <div className='text-body text-ink-4'>Loading this reranker…</div>;
    footer = <WizardFooter primary={<PrimaryButton disabled>Continue</PrimaryButton>} />;
  } else if (manage && detailQ.error) {
    main = <div className='text-body text-danger'>{errorMessage(detailQ.error, 'Couldn’t load this reranker.')}</div>;
    footer = <WizardFooter primary={<PrimaryButton disabled>Continue</PrimaryButton>} />;
  } else if (s.current === STEP_CREDENTIALS) {
    main = (
      <RerankerCredentialsStep
        providerName={displayName}
        schema={schema}
        warnings={manage ? detailQ.data?.warnings : undefined}
        value={s.cred}
        onChange={(cred) =>
          edit((prev) => ({ cred, verify: null, verified: false, keyRejected: false, storedKeyHint: null, furthest: Math.min(prev.furthest, STEP_CREDENTIALS) }))
        }
        secrets={secretsQ.data ?? []}
        environments={environments}
        verify={s.verify}
        verifying={verifyM.isPending}
        verified={s.verified}
        onVerify={onVerify}
      />
    );
    side = (
      <SummaryPanel>
        <SummaryRows>
          {schema.needsKey && (
            <SummaryRow label='Key' tone={credRef ? 'secret' : 'muted'}>
              {credRef ?? (keyOptional(schema) ? 'None' : 'Not set')}
            </SummaryRow>
          )}
          {schema.fields
            .filter((f) => s.cred.fields[f.key])
            .map((f) => (
              <SummaryRow key={f.key} label={f.label} mono>
                {s.cred.fields[f.key]}
              </SummaryRow>
            ))}
          {/* A failed Verify is a result, not "not checked". */}
          <SummaryRow label='Status' tone={s.verified ? undefined : s.verify && !s.verify.ok ? 'danger' : 'muted'}>
            {s.verified
              ? withKey
                ? `Verified${keyHint ? ` · ${keyHint}` : ''}`
                : 'Reachable'
              : s.verify && !s.verify.ok
                ? withKey
                  ? 'Verify failed'
                  : 'Not reachable'
                : 'Not checked yet'}
          </SummaryRow>
        </SummaryRows>
        <SummaryDivider />
        <SummaryNote icon='key'>
          {withKey || (schema.needsKey && !keyOptional(schema))
            ? 'The key stays in your environment secrets. This connection only stores the reference, resolved per environment.'
            : keyOptional(schema)
              ? 'The key is optional here. Without one, we call the endpoint without an Authorization header.'
              : 'No key needed. We call the endpoint directly from the server.'}
        </SummaryNote>
      </SummaryPanel>
    );
    footer = (
      <WizardFooter
        hint={NOTHING_SAVED}
        primary={
          <PrimaryButton onClick={() => goTo(STEP_RANKING)} disabled={!credReady || s.keyRejected || verifyM.isPending}>
            Continue to ranking
          </PrimaryButton>
        }
      />
    );
  } else if (s.current === STEP_RANKING) {
    main = (
      <RankingStep
        provider={provider}
        models={models}
        modelsLoading={modelsQ.isLoading}
        modelsError={modelsQ.error ? errorMessage(modelsQ.error, 'Couldn’t load the models.') : null}
        model={v.model}
        onModel={(model) => edit({ model })}
        candidates={s.candidates}
        onCandidates={(candidates) => edit({ candidates })}
        candidatesError={s.candidates === '' ? null : numbers.candidatesError}
        keepTop={s.keepTop}
        onKeepTop={(keepTop) => edit({ keepTop })}
        keepTopError={s.keepTop === '' ? null : numbers.keepTopError}
        minScore={s.minScore}
        onMinScore={(minScore) => edit({ minScore })}
      />
    );
    side = <SummaryPanel>{summaryRows}</SummaryPanel>;
    footer = (
      <WizardFooter
        onBack={back}
        hint={NOTHING_SAVED}
        primary={
          <PrimaryButton onClick={() => goTo(STEP_TEST)} disabled={!rankingReady}>
            Continue to test
          </PrimaryButton>
        }
      />
    );
  } else if (s.current === STEP_TEST) {
    main = (
      <TestStep
        question={s.question}
        onQuestion={(question) => edit({ question }, false)}
        questionRef={questionRef}
        kbOptions={kbOptions}
        knowledgeBaseId={v.knowledgeBaseId}
        onKnowledgeBase={(knowledgeBaseId) => edit({ knowledgeBaseId }, false)}
        onRun={() => {
          patch({ testNotice: null });
          runTest();
        }}
        running={testM.isPending}
        result={s.test}
        error={s.testError}
        notice={s.testNotice}
        onAdjust={() => goTo(STEP_RANKING)}
      />
    );
    footer = (
      <WizardFooter
        onBack={back}
        secondary={
          <SecondaryButton
            size='lg'
            onClick={() => {
              questionRef.current?.focus();
              questionRef.current?.select();
            }}
          >
            Try another question
          </SecondaryButton>
        }
        primary={
          <PrimaryButton onClick={() => goTo(STEP_ATTACH)} disabled={!s.test?.passed || testM.isPending}>
            Continue to attach
          </PrimaryButton>
        }
      />
    );
  } else {
    main = (
      <AttachStep
        kbOptions={kbOptions}
        loading={kbQ.isLoading}
        error={kbQ.error ? errorMessage(kbQ.error, 'Couldn’t load knowledge bases.') : null}
        selected={selectedKbs}
        onChange={(ids) => edit({ attach: ids }, false)}
        saveError={s.saveError}
      />
    );
    side = (
      <SummaryPanel>
        {summaryRows}
        <SummaryDivider />
        <SummaryRows>
          <SummaryRow label='Test'>
            {s.test?.passed ? `Passed · ${s.test.latencyMs} ms` : <span className='text-ink-5'>Not run</span>}
          </SummaryRow>
          <SummaryRow label='Knowledge bases'>{selectedKbs.length}</SummaryRow>
        </SummaryRows>
        <SummaryNote>Saving points each checked knowledge base’s retrieval at this reranker.</SummaryNote>
      </SummaryPanel>
    );
    footer = (
      <WizardFooter
        onBack={back}
        hint={s.test?.passed ? undefined : NOTHING_SAVED}
        primary={
          <PrimaryButton onClick={onSave} loading={saveM.isPending} icon='check'>
            {manage ? 'Save changes' : 'Save reranker'}
          </PrimaryButton>
        }
      />
    );
  }

  return (
    <>
      {holder}
      <ConnectionWizardShell
        provider={provider}
        title={manage ? name : `Connect ${displayName}`}
        typeLabel={TYPE_LABELS.RERANKER}
        steps={steps}
        current={s.current}
        furthest={s.furthest}
        onStepSelect={(i) => goTo(i)}
        onExit={() => confirmLeave(backHref)}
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

