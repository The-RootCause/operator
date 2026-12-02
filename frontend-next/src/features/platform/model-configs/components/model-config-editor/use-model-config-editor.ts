'use client';

import { useEffect, useState } from 'react';
import { useRouter, useSearchParams } from 'next/navigation';
import { useStore } from '@tanstack/react-form';
import { useQuery, useSuspenseQuery } from '@tanstack/react-query';
import { toast } from 'sonner';
import { useAppForm } from '@/lib/form';
import { projectQueryOptions } from '@/features/platform/projects/api/queries';
import { populateFormFromEntity } from '@/lib/form-populate';
import { getApiErrorMessage } from '../../api/service';
import {
  modelConfigQueryOptions,
  modelConfigsQueryOptions,
  orgApiKeysQueryOptions,
  providersQueryOptions
} from '../../api/queries';
import {
  useCreateApiKey,
  useCreateModelConfig,
  useTestModelConnection,
  useUpdateModelConfig
} from '../../api/mutations';
import { useTestResultStore } from '../../test-result-store';
import { modelConfigFormSchema, type ModelConfigFormValues } from '../../schemas/model-config';
import type { LlmModelConfigParams, ModelTestResult } from '@/types/platform';
import { NO_FALLBACK } from './constants';

/**
 * All of the model-config editor's state: the queries it reads, its ONE TanStack form (with the
 * create/update submit flow), the hydration effects, and every value derived from them that the
 * sections render (API-key mode, fallback candidates, connection-test state).
 */
export function useModelConfigEditor({
  orgId,
  projectId,
  modelConfigId
}: {
  orgId: string;
  projectId: string;
  modelConfigId: string;
}) {
  const isCreate = modelConfigId === 'new';
  const router = useRouter();
  const listUrl = `/orgs/${orgId}/projects/${projectId}/models`;

  const { data: providers } = useSuspenseQuery(providersQueryOptions());
  const { data: apiKeys } = useQuery(orgApiKeysQueryOptions(orgId));
  // `throwOnError`: an unknown/deleted id (404) must reach the route's error boundary (in-shell
  // not-found state), not leave the modal on its loading skeleton forever. The page's
  // server-side `ensureFound` catches the deep-link case; this covers a client-side navigation or a
  // config deleted while open.
  const { data: existingConfig } = useQuery({
    ...modelConfigQueryOptions(projectId, modelConfigId),
    enabled: !isCreate,
    throwOnError: true
  });
  // Same project-scoped list the table renders — shares its cache key, so this is usually already
  // warm by the time the drawer opens. Feeds the "Fallback model" picker below.
  const { data: projectModelConfigs } = useQuery(modelConfigsQueryOptions(projectId));
  const { data: project } = useQuery(projectQueryOptions(projectId));

  const createModelConfig = useCreateModelConfig(projectId);
  const updateModelConfig = useUpdateModelConfig(projectId, modelConfigId);
  const createApiKey = useCreateApiKey(orgId);
  const testConnection = useTestModelConnection();
  const setCachedTestResult = useTestResultStore((s) => s.setResult);

  const [apiKeyMode, setApiKeyMode] = useState<'existing' | 'new'>('existing');
  const [optionalKeyOpen, setOptionalKeyOpen] = useState(false);
  const [testResult, setTestResult] = useState<ModelTestResult | null>(null);
  const [testedSignature, setTestedSignature] = useState<string | null>(null);
  const [saveError, setSaveError] = useState<string | null>(null);
  // Collapsed by default (matches the rest of "Advanced settings"), but forced open once a saved
  // config already has a fallback configured, or once a save is rejected for a fallback-related
  // reason — so the relevant field is never hidden behind an extra click right when it matters.
  const [advancedOpen, setAdvancedOpen] = useState(false);

  function close() {
    router.push(listUrl);
  }

  const form = useAppForm({
    defaultValues: {
      provider: '',
      modelName: '',
      slug: '',
      baseUrl: '',
      apiKeyId: '',
      plaintextApiKey: '',
      temperature: 0.7,
      maxTokens: 1024,
      fallbackModelConfigId: NO_FALLBACK,
      maxRetries: 3,
      retryInitialDelayMs: 500,
      retryBackoffMultiplier: 2
    } as ModelConfigFormValues,
    validators: { onSubmit: modelConfigFormSchema },
    onSubmit: async ({ value }) => {
      setSaveError(null);
      if (supportsCustomBaseUrl && value.provider === 'OPENAI_COMPATIBLE' && !value.baseUrl) {
        toast.error('Base URL is required for OpenAI-compatible providers');
        return;
      }

      let resolvedApiKeyId: string | null = null;
      if (showApiKeySection) {
        if (apiKeyMode === 'existing') {
          if (!value.apiKeyId) {
            toast.error('Pick a key, or switch to "Enter new key"');
            return;
          }
          resolvedApiKeyId = value.apiKeyId;
        } else {
          if (!value.plaintextApiKey) {
            toast.error('Enter a key, or switch to "Use existing key"');
            return;
          }
          const created = await createApiKey.mutateAsync({
            provider: value.provider,
            name: `${providerEntry?.label ?? value.provider} key`,
            plaintextKey: value.plaintextApiKey
          });
          resolvedApiKeyId = created.id;
        }
      } else if (requiresApiKey) {
        toast.error('This provider requires an API key');
        return;
      }

      const params: LlmModelConfigParams = {
        temperature: value.temperature,
        maxTokens: value.maxTokens
      };
      if (supportsCustomBaseUrl && value.baseUrl) params.baseUrl = value.baseUrl;

      const payload = {
        provider: value.provider,
        modelName: value.modelName,
        slug: value.slug?.trim() ? value.slug.trim() : undefined,
        params,
        apiKeyId: resolvedApiKeyId,
        fallbackModelConfigId:
          value.fallbackModelConfigId && value.fallbackModelConfigId !== NO_FALLBACK
            ? value.fallbackModelConfigId
            : null,
        maxRetries: value.maxRetries,
        retryInitialDelayMs: value.retryInitialDelayMs,
        retryBackoffMultiplier: value.retryBackoffMultiplier
      };

      try {
        if (isCreate) {
          await createModelConfig.mutateAsync(payload);
          toast.success('Model created');
        } else {
          await updateModelConfig.mutateAsync(payload);
          toast.success('Model updated');
        }
        close();
      } catch (error) {
        // A cycle-detection rejection (or any other intentional 400/404 from
        // `GlobalExceptionHandler`) carries a real, readable `message` — surface it as a form
        // error next to the fields it's about, not a generic toast. Anything unrecognized
        // (network failure, a genuine 500) still falls back to the toast.
        const message = getApiErrorMessage(error);
        if (message) {
          setSaveError(message);
          setAdvancedOpen(true);
        } else {
          toast.error(
            isCreate ? "Couldn't create model. Try again." : "Couldn't save changes. Try again."
          );
        }
      }
    }
  });

  // "Add a provider" cards on the list page link here as `models/new?provider=<id>` — preselect it
  // once on open (create only; ignored for unknown/coming-soon ids).
  const searchParams = useSearchParams();
  const presetProvider = searchParams.get('provider');
  useEffect(() => {
    if (!isCreate || !presetProvider) return;
    if (providers.some((p) => p.id === presetProvider && !p.comingSoon)) {
      form.setFieldValue('provider', presetProvider);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [isCreate, presetProvider]);

  useEffect(() => {
    if (isCreate || !existingConfig) return;
    // `form.reset(newValues)` looks like the obvious call here, and does correctly update
    // `form.state.values` synchronously — but the REACTIVE store every `useStore(form.store, ...)`
    // read in this file subscribes to never re-renders off the back of it, so every field (provider,
    // model name, etc.) silently stayed showing its stale/default value after loading an existing
    // model config. Same bug, same fix as `tools/components/tool-editor/use-tool-editor-form.ts`'s comments
    // on its own `useEffect` describes: `populateFormFromEntity` sets each key through
    // `setFieldValue` instead, which does trigger the reactive store correctly.
    populateFormFromEntity(form, {
      provider: existingConfig.provider,
      modelName: existingConfig.modelName,
      slug: existingConfig.slug ?? '',
      baseUrl: existingConfig.params?.baseUrl ?? '',
      apiKeyId: existingConfig.apiKeyId ?? '',
      plaintextApiKey: '',
      temperature: existingConfig.params?.temperature ?? 0.7,
      maxTokens: existingConfig.params?.maxTokens ?? 1024,
      fallbackModelConfigId: existingConfig.fallbackModelConfigId ?? NO_FALLBACK,
      maxRetries: existingConfig.maxRetries ?? 3,
      retryInitialDelayMs: existingConfig.retryInitialDelayMs ?? 500,
      retryBackoffMultiplier: existingConfig.retryBackoffMultiplier ?? 2
    });
    setApiKeyMode('existing');
    setOptionalKeyOpen(!!existingConfig.apiKeyId);
    setTestResult(null);
    setTestedSignature(null);
    setSaveError(null);
    setAdvancedOpen(!!existingConfig.fallbackModelConfigId);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [existingConfig, isCreate]);

  const provider = useStore(form.store, (s) => s.values.provider);
  const modelName = useStore(form.store, (s) => s.values.modelName);
  const baseUrl = useStore(form.store, (s) => s.values.baseUrl);
  const apiKeyId = useStore(form.store, (s) => s.values.apiKeyId);
  const plaintextApiKey = useStore(form.store, (s) => s.values.plaintextApiKey);
  const temperature = useStore(form.store, (s) => s.values.temperature);
  const maxTokens = useStore(form.store, (s) => s.values.maxTokens);
  const fallbackModelConfigId = useStore(form.store, (s) => s.values.fallbackModelConfigId);
  const maxRetriesValue = useStore(form.store, (s) => s.values.maxRetries);

  const providerEntry = providers.find((p) => p.id === provider);
  const requiresApiKey = providerEntry?.requiresApiKey ?? false;
  const supportsCustomBaseUrl = providerEntry?.supportsCustomBaseUrl ?? false;
  const showApiKeySection = requiresApiKey || optionalKeyOpen;
  const providerApiKeys = (apiKeys ?? []).filter((k) => k.provider === provider);

  // Can't be its own fallback; excludes the config currently being edited (a no-op filter on
  // create, since `modelConfigId` is `'new'` and never matches a real id).
  const fallbackCandidates = (projectModelConfigs ?? []).filter((c) => c.id !== modelConfigId);
  const selectedFallback = fallbackCandidates.find((c) => c.id === fallbackModelConfigId);
  function candidateLabel(config: (typeof fallbackCandidates)[number]) {
    return `${providers.find((p) => p.id === config.provider)?.label ?? config.provider} / ${config.modelName}`;
  }
  // Best-effort client-side hint for the shortest possible cycle (this config's chosen fallback
  // already points straight back at it) — not a full chain walk. The backend's save-time
  // cycle-detection validation is the real enforcement point for longer chains (A→B→C→A); this is
  // just a same-turn nudge so an obvious 2-node loop doesn't need a round-trip to discover.
  const createsObviousCycle =
    !isCreate && !!selectedFallback && selectedFallback.fallbackModelConfigId === modelConfigId;

  function buildTestPayload() {
    if (!provider || !modelName) return null;
    const params: LlmModelConfigParams = { temperature, maxTokens };
    if (supportsCustomBaseUrl && baseUrl) params.baseUrl = baseUrl;

    if (showApiKeySection) {
      if (apiKeyMode === 'existing') {
        return apiKeyId ? { provider, modelName, params, apiKeyId } : null;
      }
      return plaintextApiKey ? { provider, modelName, params, plaintextApiKey } : null;
    }
    if (requiresApiKey) return null;
    return { provider, modelName, params };
  }

  const testPayload = buildTestPayload();
  const testSignature = testPayload ? JSON.stringify(testPayload) : null;
  const isTestStale = testResult !== null && testSignature !== testedSignature;

  async function handleTest() {
    if (!testPayload) return;
    const result = await testConnection.mutateAsync(testPayload);
    setTestResult(result);
    setTestedSignature(testSignature);
    if (!isCreate) setCachedTestResult(modelConfigId, result);
  }

  const isSaving =
    createModelConfig.isPending || updateModelConfig.isPending || createApiKey.isPending;
  const isLoading = !isCreate && existingConfig === undefined;

  const providerLabel = providerEntry?.label ?? provider;
  const fallbackName = selectedFallback?.modelName ?? 'none';
  const advancedSummary = `temp ${temperature ?? '–'} · ${maxTokens != null ? maxTokens.toLocaleString('en-US') : '–'} tokens · fallback ${fallbackName} · ${maxRetriesValue ?? '–'} retries`;
  const testFailed = !!testResult && !isTestStale && !testResult.success;
  const testPassed = !!testResult && !isTestStale && testResult.success;

  return {
    form,
    isCreate,
    close,
    providers,
    project,
    provider,
    providerEntry,
    requiresApiKey,
    supportsCustomBaseUrl,
    optionalKeyOpen,
    setOptionalKeyOpen,
    apiKeyMode,
    setApiKeyMode,
    providerApiKeys,
    providerLabel,
    advancedOpen,
    setAdvancedOpen,
    advancedSummary,
    fallbackCandidates,
    selectedFallback,
    candidateLabel,
    createsObviousCycle,
    saveError,
    setSaveError,
    testResult,
    setTestResult,
    setTestedSignature,
    isTestStale,
    testFailed,
    testPassed,
    testPayload,
    testConnection,
    handleTest,
    isSaving,
    isLoading
  };
}

export type ModelConfigEditor = ReturnType<typeof useModelConfigEditor>;
export type ModelConfigEditorForm = ModelConfigEditor['form'];
