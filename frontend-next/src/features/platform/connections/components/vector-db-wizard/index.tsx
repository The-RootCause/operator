'use client';

/**
 * Vector database connection wizard (contract
 * `docs/integrations-contract.md` §0 + §3). Steps: Connection → Index → Test → Use in knowledge.
 *
 *  - Connection: the provider's fields, rendered generically from
 *    `GET …/vector-databases/catalog/{provider}/fields`, plus the credential picker. There is no
 *    verify endpoint for vector DBs — the Test step is the verification.
 *  - Index, Test (per-environment round trip; "Retry staging" re-runs one env and
 *    merges, "Skip staging for now" adds it to `skippedEnvironments`), Use in knowledge.
 *  - Nothing is saved until the test passes: save sends the passing `testRunId`. Editing anything
 *    the test covered afterwards invalidates it (the tested payload key no longer matches).
 */

import {
  credentialBody,
  credentialComplete,
  credentialRefOf,
  emptyCredentialState,
  fieldsComplete,
  type CredentialState
} from '@/components/platform/connection-wizard/credentials';
import { useLeaveGuard } from '@/components/platform/connection-wizard/use-leave-guard';
import { ConnectionWizardShell, PrimaryButton, SecondaryButton, WizardFooter } from '@/components/platform/connection-wizard/wizard-shell';
import { WizardCallout } from '@/components/platform/connection-wizard/primitives';
import { providerName } from '@/components/icons/provider-tile';
import { environmentsQueryOptions } from '@/features/platform/environments/api/queries';
import { useQuery } from '@tanstack/react-query';
import { toast } from 'sonner';
import { useRouter } from 'next/navigation';
import * as React from 'react';
import { useDeleteVectorDb, useSaveVectorDb, useTestVectorDb } from '../../api/mutations';
import {
  connectionCatalogQueryOptions,
  connectionsQueryOptions,
  knowledgeBaseOptionsQueryOptions,
  modelConfigOptionsQueryOptions,
  providerSchemaQueryOptions,
  secretOptionsQueryOptions,
  vectorDbQueryOptions
} from '../../api/queries';
import type { SecretOption } from '../../api/service';
import { isTestRequiredError, TYPE_LABELS, type VectorDbIndex, type VectorDbPayload, type VectorTestResult } from '../../types';
import type { ConnectionWizardProps } from '../wizard-props';
import { ConnectionStep } from './connection-step';
import { IndexStep } from './index-step';
import { KnowledgeStep } from './knowledge-step';
import { VectorDbSidePanel } from './side-panel';
import { TestStep } from './test-step';
import { collectionNameValid, connectionSummary, DEFAULT_METADATA_FIELDS, errorMessage, mergeRetry, SIMILARITY_LABELS, slugify } from './util';

const STEP_CONNECTION = 0;
const STEP_INDEX = 1;
const STEP_TEST = 2;
const STEP_KNOWLEDGE = 3;

interface WizardState {
  current: number;
  furthest: number;
  cred: CredentialState;
  index: VectorDbIndex;
  useInKnowledge: VectorDbPayload['useInKnowledge'];
  skipped: string[];
  test: VectorTestResult | null;
  /** Payload key the `test` ran against; a mismatch means the test is stale. */
  testedKey: string | null;
  testError: string | null;
  /** 409 test_required message from a save. */
  testNotice: string | null;
  saveError: string | null;
  dirty: boolean;
  /** Prefill applied (defaults or manage-mode detail). */
  ready: boolean;
}

const EMPTY_INDEX: VectorDbIndex = {
  mode: 'CREATE',
  collectionName: '',
  embeddingModelConfigId: null,
  dimensions: null,
  similarity: 'COSINE',
  separatePerEnvironment: true,
  metadataFields: DEFAULT_METADATA_FIELDS
};

export function VectorDbWizard({ projectId, provider, connectionId, backHref }: ConnectionWizardProps) {
  const router = useRouter();
  const manage = !!connectionId;

  // ---- lookups ---------------------------------------------------------------------------------
  const envQ = useQuery(environmentsQueryOptions(projectId));
  const catalogQ = useQuery(connectionCatalogQueryOptions(projectId, 'VECTOR_DATABASE'));
  const schemaQ = useQuery(providerSchemaQueryOptions(projectId, 'VECTOR_DATABASE', provider));
  const secretsQ = useQuery(secretOptionsQueryOptions(projectId));
  const modelsQ = useQuery(modelConfigOptionsQueryOptions(projectId));
  const kbQ = useQuery(knowledgeBaseOptionsQueryOptions(projectId));
  // Declared before the detail query so a finished delete turns it off (no refetch of a 404).
  const deleteM = useDeleteVectorDb();
  const detailQ = useQuery({ ...vectorDbQueryOptions(connectionId ?? ''), enabled: manage && !deleteM.isSuccess });
  const listQ = useQuery({ ...connectionsQueryOptions(projectId), enabled: manage });

  const environments = React.useMemo(() => envQ.data ?? [], [envQ.data]);
  const entry = catalogQ.data?.find((c) => c.provider === provider);
  const providerLabel = entry?.name ?? providerName(provider);
  const summaryRow = listQ.data?.find((c) => c.id === connectionId);
  // Provider schema (fields + key spec). The real fields endpoint lists the key as a `credentialRef`
  // field; the API layer splits it out (Qdrant: optional, "Required for Qdrant Cloud").
  const schema = schemaQ.data;
  const fields = React.useMemo(
    () => (schema && schema.fields.length > 0 ? schema.fields : (entry?.fields ?? [])),
    [schema, entry?.fields]
  );
  const needsKey = schema?.needsKey ?? entry?.needsKey ?? true;
  const keyRequired = needsKey && (schema?.keyRequired ?? true);
  const isPg = provider === 'PGVECTOR';
  const keyLabel = schema?.keyLabel ?? (isPg ? 'Database password' : 'API key');
  const suggestedSecret = isPg && !schema?.keyLabel ? 'PGVECTOR_PASSWORD' : (schema?.suggestedSecretName ?? `${provider}_KEY`);
  const embeddingModels = React.useMemo(() => (modelsQ.data ?? []).filter((m) => m.kind === 'EMBEDDING'), [modelsQ.data]);

  // ---- state ----------------------------------------------------------------------------------
  const [s, setS] = React.useState<WizardState>(() => ({
    current: STEP_CONNECTION,
    furthest: STEP_CONNECTION,
    cred: emptyCredentialState(suggestedSecret, []),
    index: EMPTY_INDEX,
    useInKnowledge: { mode: 'START_FRESH', knowledgeBaseIds: [] },
    skipped: [],
    test: null,
    testedKey: null,
    testError: null,
    testNotice: null,
    saveError: null,
    dirty: false,
    ready: false
  }));
  const patch = React.useCallback((p: Partial<WizardState>) => setS((x) => ({ ...x, ...p })), []);
  const edit = React.useCallback((p: Partial<WizardState>) => setS((x) => ({ ...x, ...p, dirty: true })), []);

  // Prefill once lookups are in: new → defaults (an existing `secrets.<PROVIDER>_KEY` if present,
  // first embedding model, a collection named after the first KB); manage → the saved detail.
  const lookupsReady = envQ.isSuccess && schemaQ.isFetched && secretsQ.isFetched && modelsQ.isFetched && kbQ.isFetched;
  React.useEffect(() => {
    if (s.ready || !lookupsReady) return;
    const envIds = environments.map((e) => e.id);
    if (manage) {
      const d = detailQ.data;
      if (!d || (!d.environments && !listQ.isFetched)) return;
      const fix = d.environments
        ? d.environments.some((e) => e.lastTestStatus === 'FAILED' || (e.enabled && e.credentialStatus !== 'OK'))
        : summaryRow?.action === 'FIX';
      setS((x) => ({
        ...x,
        ready: true,
        current: fix ? STEP_TEST : STEP_CONNECTION,
        furthest: STEP_KNOWLEDGE,
        cred: {
          ...emptyCredentialState(suggestedSecret, envIds),
          mode: d.credentialRef || keyRequired ? 'existing' : 'paste',
          credentialRef: d.credentialRef,
          fields: { ...d.connection }
        },
        index: { ...d.index, metadataFields: d.index.metadataFields.map((f) => ({ ...f })) },
        useInKnowledge: d.useInKnowledge ?? { mode: 'START_FRESH', knowledgeBaseIds: [] },
        skipped: d.skippedEnvironments ?? []
      }));
      return;
    }
    const existing = secretsQ.data?.find((sec) => sec.name === suggestedSecret);
    const firstModel = embeddingModels[0];
    const kb = kbQ.data?.[0];
    setS((x) => ({
      ...x,
      ready: true,
      cred: existing && keyRequired
        ? { ...emptyCredentialState(suggestedSecret, envIds), mode: 'existing', credentialRef: existing.ref }
        : emptyCredentialState(suggestedSecret, envIds),
      index: {
        ...x.index,
        collectionName: kb ? slugify(kb.name) : 'knowledge',
        embeddingModelConfigId: firstModel?.modelConfigId ?? null,
        dimensions: firstModel?.dimensions ?? null
      }
    }));
  }, [s.ready, lookupsReady, manage, detailQ.data, listQ.isFetched, summaryRow?.action, environments, secretsQ.data, embeddingModels, kbQ.data, suggestedSecret, keyRequired]);

  // Manage mode: the stored secret may not be in the lookup (or lack env coverage info) — keep it selectable.
  const secrets: SecretOption[] = React.useMemo(() => {
    const list = secretsQ.data ?? [];
    const ref = detailQ.data?.credentialRef;
    if (!ref || list.some((x) => x.ref === ref)) return list;
    const envStatus = detailQ.data?.environments ?? summaryRow?.environments ?? [];
    const missing = new Set(envStatus.filter((e) => e.credentialStatus !== 'OK').map((e) => e.environmentId));
    return [...list, { name: ref.replace(/^secrets\./, ''), ref, environmentIds: environments.map((e) => e.id).filter((id) => !missing.has(id)) }];
  }, [secretsQ.data, detailQ.data?.credentialRef, detailQ.data?.environments, summaryRow?.environments, environments]);

  // ---- payload / test validity ---------------------------------------------------------------
  const payload = React.useMemo<VectorDbPayload>(
    () => ({
      provider,
      name: detailQ.data?.name ?? providerLabel,
      connection: s.cred.fields,
      ...(needsKey && credentialComplete(s.cred, true) ? credentialBody(s.cred) : { credentialRef: null }),
      index: { ...s.index, metadataFields: s.index.metadataFields.filter((f) => f.name.trim()) },
      useInKnowledge: s.useInKnowledge,
      skippedEnvironments: s.skipped
    }),
    [provider, detailQ.data?.name, providerLabel, s.cred, s.index, s.useInKnowledge, s.skipped, needsKey]
  );
  // What the test covers: connection, credential, index (not KB choice / skips).
  const testKey = React.useMemo(
    () => JSON.stringify([payload.connection, payload.credentialRef, payload.secretValue ?? null, payload.index]),
    [payload]
  );
  const test = s.test && s.testedKey === testKey ? s.test : null;
  const openProblems = test ? test.problems.filter((p) => !s.skipped.includes(p.environmentId)) : [];
  const testPassed = !!test && openProblems.length === 0;

  // ---- mutations ------------------------------------------------------------------------------
  const testM = useTestVectorDb(projectId);
  const saveM = useSaveVectorDb(projectId, connectionId);
  const [retrying, setRetrying] = React.useState<string | null>(null);

  const runTest = React.useCallback(() => {
    const key = testKey;
    patch({ testError: null, testNotice: null, test: null, testedKey: null });
    testM.mutate(payload, {
      onSuccess: (res) => patch({ test: res, testedKey: key }),
      onError: (e) => patch({ testError: errorMessage(e, 'The test request failed.') })
    });
  }, [payload, testKey, testM, patch]);

  const retryEnv = (envId: string) => {
    const prev = test;
    if (!prev) return;
    const key = testKey;
    setRetrying(envId);
    testM.mutate(
      { ...payload, environmentIds: [envId] },
      {
        onSuccess: (res) => patch({ test: mergeRetry(prev, res, [envId]), testedKey: key }),
        onError: (e) => patch({ testError: errorMessage(e, 'The retry failed.') }),
        onSettled: () => setRetrying(null)
      }
    );
  };

  // Entering the Test step runs the test (unless there's a fresh result or a 409 notice to read).
  React.useEffect(() => {
    if (s.current !== STEP_TEST || !s.ready) return;
    if (test || testM.isPending || s.testError || s.testNotice) return;
    runTest();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- run on entry / when the result goes stale
  }, [s.current, s.ready, test]);

  // ---- navigation -----------------------------------------------------------------------------
  const { holder, modal, confirmLeave, release } = useLeaveGuard(s.dirty);
  const go = (i: number) => setS((x) => ({ ...x, current: i, furthest: Math.max(x.furthest, i), saveError: null }));

  const connectionOk = fieldsComplete(fields, s.cred.fields) && credentialComplete(s.cred, keyRequired);
  const indexOk =
    collectionNameValid(s.index.collectionName) &&
    !!s.index.embeddingModelConfigId &&
    !!s.index.dimensions &&
    new Set(payload.index.metadataFields.map((f) => f.name)).size === payload.index.metadataFields.length;
  // The stepper can't jump past a step whose inputs are invalid (clearing the collection
  // name and clicking "Test" in the stepper bypassed the disabled Continue button).
  const reach = !connectionOk
    ? STEP_CONNECTION
    : !indexOk
      ? Math.min(s.furthest, STEP_INDEX)
      : !testPassed
        ? Math.min(s.furthest, STEP_TEST)
        : s.furthest;

  const save = () => {
    if (!test) return;
    patch({ saveError: null });
    saveM.mutate(
      { ...payload, testRunId: test.testRunId },
      {
        onSuccess: () => {
          release();
          toast.success(manage ? 'Changes saved' : `${providerLabel} connected`);
          router.push(backHref);
        },
        onError: (e) => {
          if (isTestRequiredError(e)) {
            setS((x) => ({ ...x, current: STEP_TEST, test: null, testedKey: null, testNotice: e.message }));
            return;
          }
          patch({ saveError: errorMessage(e, 'The server didn’t accept this connection.') });
        }
      }
    );
  };

  const confirmDelete = () =>
    modal.confirm({
      title: `Delete ${detailQ.data?.name ?? providerLabel}?`,
      content: 'Knowledge bases using this database go back to the built-in store and need a re-index. Data in the database itself is not deleted.',
      okText: 'Delete',
      okButtonProps: { danger: true },
      onOk: () =>
        deleteM.mutateAsync(connectionId!).then(
          () => {
            release();
            toast.success('Connection deleted');
            router.push(backHref);
          },
          (e) => {
            toast.error(errorMessage(e, 'Couldn’t delete the connection.'));
          }
        )
    });

  // ---- step defs ------------------------------------------------------------------------------
  const done = (i: number) => i <= s.furthest && i !== s.current;
  const connSummary = connectionSummary(providerLabel, provider, fields, s.cred.fields);
  const fieldCount = payload.index.metadataFields.length;
  const kbCount = s.useInKnowledge.knowledgeBaseIds.length;
  const skippedNames = environments.filter((e) => s.skipped.includes(e.id)).map((e) => e.name);
  const steps = [
    { key: 'connection', label: 'Connection', sublabel: done(0) && connSummary ? connSummary : 'Cluster and key' },
    {
      key: 'index',
      label: 'Index',
      sublabel:
        done(1) && s.index.dimensions
          ? `${s.index.dimensions} · ${SIMILARITY_LABELS[s.index.similarity].toLowerCase()} · ${fieldCount} field${fieldCount === 1 ? '' : 's'}`
          : 'Collection and fields'
    },
    {
      key: 'test',
      label: 'Test',
      sublabel: done(2) && testPassed && skippedNames.length ? `Passed · ${skippedNames.join(', ')} skipped` : 'Write, search, clean up'
    },
    {
      key: 'knowledge',
      label: 'Use in knowledge',
      sublabel:
        done(3) ? (s.useInKnowledge.mode === 'MOVE' ? `Move ${kbCount} knowledge base${kbCount === 1 ? '' : 's'}` : 'Start fresh') : 'Move or start fresh'
    }
  ];

  // ---- footer ---------------------------------------------------------------------------------
  const failingEnvs = openProblems.map((p) => p.envName);
  const footer = (() => {
    if (s.current === STEP_CONNECTION)
      return (
        <WizardFooter
          hint='Nothing is created until the test passes'
          primary={
            <PrimaryButton disabled={!connectionOk} onClick={() => go(STEP_INDEX)}>
              Continue
            </PrimaryButton>
          }
        />
      );
    if (s.current === STEP_INDEX)
      return (
        <WizardFooter
          onBack={() => go(STEP_CONNECTION)}
          hint='Nothing is created until the test passes'
          primary={
            <PrimaryButton disabled={!indexOk || !connectionOk} onClick={() => go(STEP_TEST)}>
              Continue to test
            </PrimaryButton>
          }
        />
      );
    if (s.current === STEP_TEST)
      return (
        <WizardFooter
          onBack={() => go(STEP_INDEX)}
          secondary={
            failingEnvs.length > 0 && !retrying ? (
              <SecondaryButton
                size='lg'
                onClick={() =>
                  edit({ skipped: [...new Set([...s.skipped, ...openProblems.map((p) => p.environmentId)])] })
                }
              >
                Skip {failingEnvs.join(', ')} for now
              </SecondaryButton>
            ) : undefined
          }
          primary={
            <PrimaryButton disabled={!testPassed || testM.isPending} onClick={() => go(STEP_KNOWLEDGE)}>
              Continue
            </PrimaryButton>
          }
        />
      );
    return (
      <WizardFooter
        onBack={() => go(STEP_TEST)}
        hint={!testPassed ? 'Run the test again before saving' : undefined}
        primary={
          <PrimaryButton
            icon={null}
            loading={saveM.isPending}
            disabled={!testPassed || (s.useInKnowledge.mode === 'MOVE' && kbCount === 0)}
            onClick={save}
          >
            {manage ? 'Save changes' : 'Save connection'}
          </PrimaryButton>
        }
      />
    );
  })();

  // ---- render ---------------------------------------------------------------------------------
  const loadError = (manage && detailQ.error) || envQ.error;
  let body: React.ReactNode;
  if (loadError) {
    body = (
      <WizardCallout tone='danger' title='Couldn’t load this wizard'>
        {errorMessage(loadError, 'The server didn’t answer.')}
      </WizardCallout>
    );
  } else if (!s.ready) {
    body = <div className='text-body text-ink-4'>{manage ? 'Loading connection…' : 'Loading…'}</div>;
  } else if (s.current === STEP_CONNECTION) {
    body = (
      <ConnectionStep
        providerLabel={providerLabel}
        fields={fields}
        fieldsLoading={schemaQ.isLoading}
        fieldsError={schemaQ.error ? errorMessage(schemaQ.error, 'Couldn’t load this provider’s fields.') : null}
        needsKey={needsKey}
        keyRequired={keyRequired}
        keyHelp={schema?.keyHelp ?? null}
        keyLabel={keyLabel}
        keyHint={manage && detailQ.data?.keyHint && credentialRefOf(s.cred) === detailQ.data.credentialRef && s.cred.mode === 'existing' ? detailQ.data.keyHint : null}
        value={s.cred}
        onChange={(cred) => edit({ cred })}
        secrets={secrets}
        environments={environments}
      />
    );
  } else if (s.current === STEP_INDEX) {
    body = (
      <IndexStep
        projectId={projectId}
        provider={provider}
        value={s.index}
        onChange={(p) => edit({ index: { ...s.index, ...p } })}
        embeddingModels={embeddingModels}
        environments={environments}
      />
    );
  } else if (s.current === STEP_TEST) {
    body = (
      <TestStep
        result={test}
        running={testM.isPending && !retrying}
        retrying={retrying}
        error={s.testError}
        notice={s.testNotice}
        environments={test?.environments?.map((e) => ({ id: e.environmentId, name: e.envName })) ?? environments}
        skipped={s.skipped}
        onRetry={retryEnv}
        onRunAgain={runTest}
      />
    );
  } else {
    body = (
      <KnowledgeStep
        value={s.useInKnowledge}
        onChange={(useInKnowledge) => edit({ useInKnowledge })}
        knowledgeBases={kbQ.data ?? []}
        loading={kbQ.isLoading}
        connectionId={connectionId}
        saveError={s.saveError}
      />
    );
  }

  return (
    <>
      {holder}
      <ConnectionWizardShell
        provider={provider}
        title={manage ? (detailQ.data?.name ?? providerLabel) : `Connect ${providerLabel}`}
        typeLabel={TYPE_LABELS.VECTOR_DATABASE}
        steps={steps}
        current={s.current}
        furthest={reach}
        onStepSelect={(i) => {
          if (i <= reach) go(i);
        }}
        onExit={() => confirmLeave(backHref)}
        headerExtra={
          manage ? (
            <SecondaryButton tone='danger' size='md' icon='delete' onClick={confirmDelete}>
              Delete
            </SecondaryButton>
          ) : undefined
        }
        sidePanel={
          s.ready && s.current !== STEP_TEST ? (
            <VectorDbSidePanel
              step={s.current}
              fields={fields}
              cred={s.cred}
              needsKey={needsKey}
              keyLabel={isPg ? 'Password' : 'Key'}
              keyRef={payload.credentialRef}
              index={s.index}
              environments={environments}
              useInKnowledge={s.useInKnowledge}
              knowledgeBases={kbQ.data ?? []}
              skippedNames={skippedNames}
            />
          ) : undefined
        }
        footer={footer}
      >
        {body}
      </ConnectionWizardShell>
    </>
  );
}
