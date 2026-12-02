import { providerName } from '@/components/icons/provider-tile';
import {
  credentialRefOf,
  emptyCredentialState
} from '@/components/platform/connection-wizard/credentials';
import { useLeaveGuard } from '@/components/platform/connection-wizard/use-leave-guard';
import {
  useDiscoverModels,
  useSaveModelConnection,
  useTestModelConnection,
  useVerifyModelCredentials
} from '@/features/platform/connections/api/mutations';
import { modelConnectionDeleteImpactQueryOptions } from '@/features/platform/connections/api/queries';
import {
  isInUseError,
  isTestRequiredError,
  type DiscoverResult,
  type ModelConnectionDeleteImpact,
  type ModelLimits,
  type ModelSelection
} from '@/features/platform/connections/types';
import { useQueryClient } from '@tanstack/react-query';
import { toast } from 'sonner';
import { useRouter } from 'next/navigation';
import * as React from 'react';
import type { ConnectionWizardProps } from '../wizard-props';
import { errorMessage, testErrorMessage } from './errors';
import { defaultFallbackId } from './models-step';
import {
  credentialKey,
  credentialRequest,
  DEFAULT_LIMITS,
  DEFAULT_PROMPT,
  defaultSelection,
  deleteConfirmText,
  distinctName,
  fromDetail,
  isChatKind,
  isVerified,
  mergeSelection,
  noKey,
  normalizeRoles,
  testHash,
  testPassed,
  toTestRequest,
  toPayload,
  type Draft
} from './state';
import { useLanguageModelWizardData } from './use-wizard-data';

/** All of the language-model wizard's data, draft state, derived values and actions. */
export function useLanguageModelWizard({
  projectId,
  provider,
  connectionId,
  backHref
}: Pick<ConnectionWizardProps, 'projectId' | 'provider' | 'connectionId' | 'backHref'>) {
  const router = useRouter();
  const queryClient = useQueryClient();
  const manage = !!connectionId;

  // ---- data ---------------------------------------------------------------------------------
  const {
    envQ,
    secretsQ,
    catalogQ,
    connectionsQ,
    schemaQ,
    configsQ,
    deleteM,
    detailQ,
    environments,
    envIds,
    secrets,
    defaultEnv,
    agentsQ,
    mainAgent,
    schema,
    name,
    fallbacks,
    otherConfigs,
    existingDefaults
  } = useLanguageModelWizardData({ projectId, provider, connectionId });

  // ---- state --------------------------------------------------------------------------------
  const [draft, setDraft] = React.useState<Draft | null>(null);
  const [step, setStep] = React.useState(0);
  const [furthest, setFurthest] = React.useState(0);
  const [touched, setTouched] = React.useState(false);
  const [discoverError, setDiscoverError] = React.useState<string | null>(null);
  const [saveError, setSaveError] = React.useState<string | null>(null);
  const [inUseError, setInUseError] = React.useState<string | null>(null);
  const [deleteError, setDeleteError] = React.useState<string | null>(null);
  const [testError, setTestError] = React.useState<string | null>(null);

  const verifyM = useVerifyModelCredentials(projectId);
  const discoverM = useDiscoverModels(projectId);
  const testM = useTestModelConnection(projectId);
  const saveM = useSaveModelConnection(projectId, connectionId);
  const { holder, modal, confirmLeave, release } = useLeaveGuard(touched && !saveM.isSuccess);

  const update = React.useCallback((fn: (d: Draft) => Draft) => {
    setTouched(true);
    setDraft((d) => (d ? fn(d) : d));
  }, []);

  const applyDiscovered = React.useCallback(
    (res: DiscoverResult) => {
      setDraft((d) => {
        if (!d) return d;
        if (d.models.length === 0)
          return {
            ...d,
            discovered: res.models,
            discoveredTotal: res.total,
            models: defaultSelection(res.models, existingDefaults)
          };
        const merged = mergeSelection(res.models, d.models, existingDefaults);
        return {
          ...d,
          discovered: merged.list,
          discoveredTotal: res.total,
          models: normalizeRoles(merged.list, merged.models, existingDefaults)
        };
      });
    },
    [existingDefaults]
  );

  // One-time init (during render, not in an effect) once lookups — and, in manage mode, the saved
  // connection — are in.
  const ready =
    envQ.isFetched &&
    secretsQ.isFetched &&
    configsQ.isFetched &&
    catalogQ.isFetched &&
    connectionsQ.isFetched &&
    schemaQ.isFetched &&
    (!manage || detailQ.isSuccess);
  if (ready && !draft) {
    // A second connection for an already-connected provider ("Add another") gets its own name.
    const takenNames = (connectionsQ.data ?? [])
      .filter((c) => c.id !== connectionId)
      .map((c) => c.name);
    const suggested = secrets.find((s) => s.name === schema.suggestedSecretName);
    const cred = emptyCredentialState(schema.suggestedSecretName, envIds);
    const base: Draft = {
      name: manage ? name : distinctName(name, takenNames),
      cred: suggested ? { ...cred, mode: 'existing', credentialRef: suggested.ref } : cred,
      verify: null,
      verifiedFor: null,
      discovered: null,
      discoveredTotal: null,
      models: [],
      limits: DEFAULT_LIMITS,
      // No fallback unless another connection's default chat model is known to work
      // (preselecting the first listed model picked one that wasn't installed).
      fallbackId: defaultFallbackId(configsQ.data ?? [], provider, connectionId ?? null),
      envs: Object.fromEntries(envIds.map((id) => [id, true])),
      prompt: DEFAULT_PROMPT,
      test: null,
      testedFor: null,
      testRequired: null
    };
    if (manage && detailQ.data) {
      const d = fromDetail(detailQ.data, base);
      const merged = mergeSelection([], d.models, existingDefaults);
      setDraft({ ...d, discovered: merged.list, models: merged.models });
      setFurthest(3);
    } else {
      setDraft(base);
    }
  }

  // Manage mode: refresh the model list from the provider once (keeps the saved selection).
  const refreshed = React.useRef(false);
  React.useEffect(() => {
    if (!manage || !draft || refreshed.current) return;
    refreshed.current = true;
    discoverM.mutate(credentialRequest(provider, draft.cred), {
      onSuccess: applyDiscovered,
      onError: (e) => setDiscoverError(errorMessage(e))
    });
  }, [manage, draft, discoverM, provider, applyDiscovered]);

  // ---- derived ------------------------------------------------------------------------------
  const list = draft?.discovered ?? null;
  const verified = draft ? isVerified(draft) : false;
  const passed = draft ? testPassed(draft) : false;
  const hash = draft ? testHash(draft) : '';
  const total = draft?.discoveredTotal ?? list?.length ?? 0;
  const enabledModels = draft?.models.filter((m) => m.enabled) ?? [];
  const hasChat =
    !!list &&
    enabledModels.some((m) => isChatKind(list.find((x) => x.id === m.id)?.kind ?? 'CHAT'));
  const reach =
    !draft || !verified || !list ? 0 : !manage && !passed ? Math.min(furthest, 2) : furthest;
  const keyGiven = !!draft && schema.needsKey && !noKey(draft.cred);
  const credentialRef = draft && keyGiven ? credentialRefOf(draft.cred) : null;
  const secretName =
    schema.needsKey && credentialRef ? credentialRef.replace(/^secrets\./, '') : null;
  const keyEnvIds = React.useMemo(() => {
    if (!draft) return [];
    if (draft.cred.mode === 'paste') return draft.cred.secretEnvironmentIds;
    return secrets.find((s) => s.ref === draft.cred.credentialRef)?.environmentIds ?? [];
  }, [draft, secrets]);
  const missingKeyEnvs = keyGiven
    ? environments.filter((e) => draft?.envs[e.id] && !keyEnvIds.includes(e.id))
    : [];
  const fallbackOption = draft?.fallbackId
    ? configsQ.data?.find((o) => o.modelConfigId === draft.fallbackId)
    : undefined;
  const fallbackName = fallbackOption
    ? `${fallbackOption.connectionName} · ${fallbackOption.modelId}`
    : null;

  // Shown in the Models step only while this draft doesn't take the role over itself.
  const otherDefaults = otherConfigs
    .filter(
      (o) =>
        (o.role === 'DEFAULT_CHAT' && !enabledModels.some((m) => m.role === 'DEFAULT_CHAT')) ||
        (o.role === 'DEFAULT_EMBEDDING' &&
          !enabledModels.some((m) => m.role === 'DEFAULT_EMBEDDING'))
    )
    .map(
      (o) =>
        `default ${o.role === 'DEFAULT_CHAT' ? 'chat' : 'embedding'}: ${o.connectionName} · ${o.modelId}`
    );

  const go = (i: number) => {
    setStep(i);
    setFurthest((f) => Math.max(f, i));
  };

  // ---- actions ------------------------------------------------------------------------------
  const onVerify = async () => {
    if (!draft) return;
    const req = credentialRequest(provider, draft.cred);
    const key = credentialKey(draft.cred);
    setDiscoverError(null);
    try {
      const r = await verifyM.mutateAsync(req);
      setDraft((d) => (d ? { ...d, verify: r, verifiedFor: key } : d));
      if (!r.ok) return;
      try {
        applyDiscovered(await discoverM.mutateAsync(req));
      } catch (e) {
        setDiscoverError(errorMessage(e));
      }
    } catch (e) {
      setDraft((d) =>
        d
          ? {
              ...d,
              verify: { ok: false, keyHint: null, message: errorMessage(e) },
              verifiedFor: key
            }
          : d
      );
    }
  };

  const runTest = React.useCallback(() => {
    if (!draft) return;
    const h = testHash(draft);
    const started = Date.now();
    // The previous error stays hidden while this run is pending (see `error=` on TestStep).
    testM.mutate(toTestRequest(provider, draft, envIds, defaultEnv?.mainAgentId ?? null), {
      onSuccess: (r) => {
        setTestError(null);
        setDraft((d) => (d ? { ...d, test: r, testedFor: h } : d));
      },
      onError: (e) => setTestError(testErrorMessage(e, Date.now() - started))
    });
  }, [draft, testM, provider, envIds, defaultEnv?.mainAgentId]);

  // Entering the Test step runs the test, unless the current setup already has a result.
  const autoRanFor = React.useRef<string | null>(null);
  React.useEffect(() => {
    if (step !== 2 || !draft || testM.isPending) return;
    if (draft.testedFor === hash || autoRanFor.current === hash) return;
    if (defaultEnv?.mainAgentId && agentsQ.isLoading) return;
    autoRanFor.current = hash;
    runTest();
  }, [step, draft, hash, testM.isPending, runTest, defaultEnv?.mainAgentId, agentsQ.isLoading]);

  const onSave = () => {
    if (!draft) return;
    setSaveError(null);
    if (!passed || !draft.test) {
      setDraft((d) =>
        d
          ? {
              ...d,
              testRequired: 'Your setup changed since the last test. Run it again, then save.'
            }
          : d
      );
      setStep(2);
      return;
    }
    saveM.mutate(
      {
        ...toPayload(provider, draft, envIds),
        testRunId: draft.test.testRunId
      },
      {
        onSuccess: (saved) => {
          release();
          toast.success(
            manage
              ? `${saved?.name ?? draft.name} updated`
              : `${saved?.name ?? draft.name} connected`
          );
          router.push(backHref);
        },
        onError: (e) => {
          if (isTestRequiredError(e)) {
            autoRanFor.current = null;
            setDraft((d) =>
              d ? { ...d, test: null, testedFor: null, testRequired: e.message } : d
            );
            setStep(2);
          } else if (isInUseError(e)) {
            // Turning off a model something still uses: back to Models, where the message shows.
            setInUseError(e.message);
            setStep(1);
          } else setSaveError(errorMessage(e));
        }
      }
    );
  };

  const onDelete = async () => {
    if (!connectionId) return;
    // The backend refuses (409 IN_USE) while an agent, knowledge base or connection still uses one
    // of these models; what deleting can change is the project DEFAULT. Ask the backend
    // which model takes each vacated default over (only a healthy, kind-matching one) so the
    // confirmation names the exact outcome.
    let impact: ModelConnectionDeleteImpact | null = null;
    try {
      impact = await queryClient.fetchQuery(modelConnectionDeleteImpactQueryOptions(connectionId));
    } catch {
      impact = null;
    }
    const roles = impact?.roles ?? [];
    const content = deleteConfirmText(impact, providerName);
    modal.confirm({
      title: `Delete ${draft?.name ?? name}?`,
      content,
      okText: 'Delete',
      okButtonProps: { danger: true },
      cancelText: 'Keep it',
      width: 420,
      onOk: async () => {
        try {
          await deleteM.mutateAsync(connectionId);
          release();
          const unset = roles.some((r) => !r.modelConfigId);
          toast.success(
            `${draft?.name ?? name} deleted`,
            roles.length
              ? {
                  description: unset
                    ? 'A project default is now unset: choose one under Models & data.'
                    : 'The project default moved as described.'
                }
              : undefined
          );
          router.push(backHref);
        } catch (e) {
          setDeleteError(errorMessage(e));
        }
      }
    });
  };

  const setModels = (models: ModelSelection[]) => {
    setInUseError(null);
    update((d) => ({
      ...d,
      models: normalizeRoles(list ?? [], models, existingDefaults)
    }));
  };
  const setLimits = (limits: ModelLimits) => update((d) => ({ ...d, limits }));

  // The Test step's "Run" button: marks this setup as already run so the auto-run doesn't repeat it.
  const onRunTest = () => {
    autoRanFor.current = hash;
    runTest();
  };

  return {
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
  };
}
