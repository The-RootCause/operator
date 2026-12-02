'use client';

import { useRef, useState } from 'react';
import { useRouter } from 'next/navigation';
import { useStore } from '@tanstack/react-form';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { toast } from 'sonner';
import { useAppForm } from '@/lib/form';
import { buildVariableSuggestions } from '@/components/forms/fields/variable-autocomplete/variable-autocomplete';
import { agentFormSchema, type AgentFormValues } from '../../schemas/agent';
import { useCreateAgent, useDeleteAgent, useUpdateAgent } from '../../api/mutations';
import {
  agentConversationCountQueryOptions,
  agentReachabilityQueryOptions,
  agentsQueryOptions
} from '../../api/queries';
import { StaleBaseConflictError } from '../../api/service';
import type { StaleSaveConflict, StaleSaveField } from '@/components/platform/stale-save-dialog';
import { environmentVariablesQueryOptions } from '@/features/platform/environment-variables/api/queries';
import { stateVariablesQueryOptions } from '@/features/platform/state-variables/api/queries';
import {
  environmentQueryOptions,
  environmentsQueryOptions
} from '@/features/platform/environments/api/queries';
import { getErrorMessage, mutationErrorMessage } from '@/lib/platform-api/errors';
import {
  formToRuntime,
  routingFieldError,
  runtimeEquals,
  runtimeToForm,
  validateRuntimeForm,
  type RuntimeFormState
} from '../../lib/runtime-options';
import {
  applyGuardrails,
  formToGuardrails,
  guardrailsToForm,
  validateReplyChecksForm,
  type ReplyChecksFormState
} from '../../lib/reply-checks';
import { orgApiKeysQueryOptions } from '@/features/platform/model-configs/api/queries';
import { useOrgRole } from '@/hooks/use-org-role';
import { useIsGitlessProject } from '@/hooks/use-is-gitless-project';
import type { Agent, LlmModelConfig } from '@/types/platform';
import { FIELD_LABELS } from './agent-form-constants';

export type AgentFormArgs = {
  orgId: string;
  projectId: string;
  envId: string;
  agentId: string;
  agent: Agent | null;
  modelConfigs: LlmModelConfig[];
};

/** All of `AgentForm`'s state, queries, mutations and the TanStack form, in their original hook order. */
export function useAgentForm({
  orgId,
  projectId,
  envId,
  agentId,
  agent,
  modelConfigs
}: AgentFormArgs) {
  const isCreate = agent === null;
  const router = useRouter();
  const queryClient = useQueryClient();
  const base = `/orgs/${orgId}/projects/${projectId}/env/${envId}/agents`;

  const createAgent = useCreateAgent(envId);
  const updateAgent = useUpdateAgent(envId, agentId);
  const [staleBaseInfo, setStaleBaseInfo] = useState<
    (StaleSaveConflict & { mine: AgentFormValues }) | null
  >(null);
  const [chatOpen, setChatOpen] = useState(false);
  const chatComposerRef = useRef<HTMLInputElement | null>(null);
  const [removeDialogOpen, setRemoveDialogOpen] = useState(false);
  const [template, setTemplate] = useState('blank');

  // Routing fields (docs/agent-routing.md) — git-backed like the form fields, saved by the same
  // sticky bar, but kept outside the TanStack form: they're sent only when changed (absent = keep).
  const initialShared = agent?.sharedInstructionsText ?? '';
  const initialGuardrails = agent?.guardrailsText ?? '';
  const initialRuntime = agent?.runtime ?? null;
  const [sharedText, setSharedText] = useState(initialShared);
  const [guardrailsText, setGuardrailsText] = useState(initialGuardrails);
  const [runtimeForm, setRuntimeForm] = useState<RuntimeFormState>(() =>
    runtimeToForm(initialRuntime)
  );
  const [runtimeErrors, setRuntimeErrors] = useState<Record<string, string>>({});
  const [promptErrors, setPromptErrors] = useState<{
    sharedInstructionsText?: string;
    guardrailsText?: string;
  }>({});
  // §7e: a failed save also says why inline (next to the Save button), not only in a toast.
  const [saveError, setSaveError] = useState<string | null>(null);
  // Compared against the loaded runtime normalized the same way, so loading never counts as a change.
  const baselineRuntime = formToRuntime(runtimeToForm(initialRuntime), initialRuntime);
  const nextRuntime = formToRuntime(runtimeForm, initialRuntime);
  const sharedDirty = sharedText !== initialShared;
  const guardrailsDirty = guardrailsText !== initialGuardrails;
  const runtimeDirty = !runtimeEquals(nextRuntime, baselineRuntime);
  // Reply checks (`runtime.guardrails`): own card + state, overlaid on the runtime after `formToRuntime`
  // (which keeps the loaded `guardrails` key as an unknown key).
  const [replyChecksForm, setReplyChecksForm] = useState<ReplyChecksFormState>(() =>
    guardrailsToForm(initialRuntime?.guardrails)
  );
  const [replyCheckErrors, setReplyCheckErrors] = useState<Record<string, string>>({});
  const nextGuardrails = formToGuardrails(replyChecksForm);
  const replyChecksDirty = !runtimeEquals(
    applyGuardrails(null, nextGuardrails),
    applyGuardrails(null, formToGuardrails(guardrailsToForm(initialRuntime?.guardrails)))
  );
  const sentRuntime = applyGuardrails(nextRuntime, nextGuardrails);

  // Environment is needed in both modes (branch name + write mode); the agents list only decorates
  // an existing agent's header (main / subagent-of). Plain `useQuery`s — the form renders fine while
  // these are still loading.
  const { data: environment } = useQuery(environmentQueryOptions(envId));
  // Create names the default branch in its subtitle ("Main isn't affected until you merge").
  const { data: projectEnvironments } = useQuery({
    ...environmentsQueryOptions(projectId),
    enabled: isCreate
  });
  const defaultEnvName = projectEnvironments?.find((e) => e.isDefault)?.name;
  const { data: allAgents } = useQuery({
    ...agentsQueryOptions(envId),
    enabled: !isCreate
  });
  const isMainAgent = agent !== null && environment?.mainAgentId === agent.id;
  const parentAgentId = agent !== null ? agent.parentAgentId : undefined;
  const isSubagent = !!parentAgentId;
  const parentAgent = parentAgentId
    ? (allAgents?.find((a) => a.id === parentAgentId) ?? null)
    : null;
  const isPullRequestMode = environment?.writeMode === 'PULL_REQUEST';
  const branchName = environment?.branchName ?? environment?.name ?? '…';
  // Built-in versioning (no repo): saves aren't commits.
  const isGitless = useIsGitlessProject(projectId) === true;
  // Until the environment loads we can't tell whether this is the (unrenamable, undeletable) main
  // agent, so main-only/non-main-only affordances wait for it instead of flashing the wrong one.
  const envLoaded = environment !== undefined;

  const deleteAgent = useDeleteAgent(envId, agentId, isSubagent ? parentAgentId : undefined);
  // Lazy — only fetched once the confirm dialog is actually open (the backend frames
  // `conversation-count` as "the precheck a confirm dialog calls before committing").
  const conversationCountQuery = useQuery({
    ...agentConversationCountQueryOptions(envId, agentId),
    enabled: removeDialogOpen && !isCreate
  });
  // The blocking half of the same precheck — is this agent still reachable from Oracle through the
  // live `agent_subagent_edges` graph? `reachable === true` disables the confirm action below.
  const reachabilityQuery = useQuery({
    ...agentReachabilityQueryOptions(envId, agentId),
    enabled: removeDialogOpen && !isCreate
  });

  // `{{`-autocomplete for `instructionsText` — `state.`/`vars.` only, deliberately no `input.*`
  // (no "this call's arguments" exist at prompt-assembly time). A not-yet-deployed backend for
  // either endpoint just leaves these `undefined`, which `buildVariableSuggestions` tolerates.
  const { data: environmentVariables } = useQuery(environmentVariablesQueryOptions(envId));
  const { data: stateVariables } = useQuery(stateVariablesQueryOptions(envId));
  const instructionsSuggestions = buildVariableSuggestions(
    [],
    environmentVariables,
    stateVariables
  );
  // Key names for the model row's `OpenAI · key "Production"` subline — decoration only.
  // `GET /api-keys` is ADMIN-only: don't fire it (and 403) for members.
  const canReadKeys = useOrgRole(orgId).can('ADMIN');
  const { data: orgApiKeys } = useQuery({
    ...orgApiKeysQueryOptions(orgId),
    enabled: !isCreate && canReadKeys
  });
  const keyNameById = new Map((orgApiKeys ?? []).map((k) => [k.id, k.name] as const));

  const initialValues: AgentFormValues = {
    name: agent?.name ?? '',
    description: agent?.description ?? '',
    instructionsText: agent?.instructionsText ?? '',
    modelConfigId: agent?.modelConfigId ?? ''
  };

  const form = useAppForm({
    defaultValues: initialValues,
    validators: { onSubmit: agentFormSchema },
    // The page is long: a failed field (name, instructions) can sit far above the Save button, so
    // say so and bring it into view instead of a click that seems to do nothing.
    onSubmitInvalid: () => {
      toast.error('Fix the highlighted fields first.');
      if (typeof document !== 'undefined') {
        requestAnimationFrame(() =>
          document
            .querySelector('main .text-danger-text, main [aria-invalid="true"]')
            ?.scrollIntoView({ block: 'center', behavior: 'smooth' })
        );
      }
    },
    onSubmit: async ({ value }) => {
      const localRuntimeErrors = isCreate || runtimeDirty ? validateRuntimeForm(runtimeForm) : {};
      setRuntimeErrors(localRuntimeErrors);
      setPromptErrors({});
      setSaveError(null);
      if (Object.keys(localRuntimeErrors).length > 0) {
        setSaveError('Fix the highlighted Runtime fields first.');
        toast.error('Fix the highlighted Runtime fields first.');
        return;
      }
      const localReplyCheckErrors =
        isCreate || replyChecksDirty ? validateReplyChecksForm(replyChecksForm) : {};
      setReplyCheckErrors(localReplyCheckErrors);
      if (Object.keys(localReplyCheckErrors).length > 0) {
        toast.error('Fix the highlighted Reply checks fields first.');
        return;
      }
      if (isCreate) {
        await createAgent.mutateAsync(
          {
            ...value,
            sharedInstructionsText: sharedText.trim() ? sharedText : undefined,
            guardrailsText: guardrailsText.trim() ? guardrailsText : undefined,
            runtime: sentRuntime ?? undefined
          },
          {
            onSuccess: (created) => {
              toast.success(
                isPullRequestMode ? 'Agent proposed in a pull request' : 'Agent created'
              );
              router.push(`${base}/${created.id}`);
            },
            onError: (err) => {
              if (applyRoutingError(err)) return;
              const message = getErrorMessage(
                err,
                mutationErrorMessage(err, "Couldn't create agent. Try again.")
              );
              setSaveError(message);
              toast.error(message);
            }
          }
        );
        return;
      }
      await updateAgent.mutateAsync(
        // `sourceBlobSha`, not `sourceCommitSha`: the backend's stale-base check compares the blob
        // (git) or the gitless version token stored in that same field — a commit sha never matches,
        // so sending it 409'd every git-backed save. Same fix the KB settings modal already carries.
        {
          ...value,
          baseCommitSha: agent.sourceBlobSha ?? '',
          // Only what changed: an absent field keeps the stored value ('' clears a text, null the runtime).
          sharedInstructionsText: sharedDirty ? sharedText : undefined,
          guardrailsText: guardrailsDirty ? guardrailsText : undefined,
          runtime: runtimeDirty || replyChecksDirty ? sentRuntime : undefined
        },
        {
          onSuccess: () =>
            toast.success(isPullRequestMode ? 'Change proposed in a pull request' : 'Agent saved'),
          onError: (err) => {
            if (applyRoutingError(err)) return;
            if (err instanceof StaleBaseConflictError) {
              setStaleBaseInfo({
                currentHeadSha: err.currentHeadSha,
                yourBaseSha: err.yourBaseSha,
                mine: value
              });
            } else {
              const message = getErrorMessage(
                err,
                mutationErrorMessage(err, "Couldn't save agent. Try again.")
              );
              setSaveError(message);
              toast.error(message);
            }
          }
        }
      );
    }
  });

  const isPending = isCreate ? createAgent.isPending : updateAgent.isPending;

  /** A 400 on a routing field → inline error on the right card. Returns whether it was one. */
  function applyRoutingError(err: unknown): boolean {
    const routingError = routingFieldError(err);
    if (!routingError) return false;
    if (routingError.target === 'runtime' && routingError.path.startsWith('guardrails')) {
      setReplyCheckErrors({
        [`runtime.${routingError.path}`]: routingError.message
      });
    } else if (routingError.target === 'runtime') {
      setRuntimeErrors({ [routingError.path]: routingError.message });
    } else {
      setPromptErrors({ [routingError.target]: routingError.message });
    }
    setSaveError(routingError.message);
    toast.error(routingError.message);
    return true;
  }

  const modelLabel = (id: unknown) => {
    if (typeof id !== 'string' || id === '') return '';
    const mc = modelConfigs.find((m) => m.id === id);
    return mc ? `${mc.modelName} · ${mc.provider}` : id;
  };
  const staleSaveFields: StaleSaveField[] = [
    { key: 'name', label: 'Name' },
    { key: 'description', label: 'Description' },
    { key: 'instructionsText', label: 'Instructions' },
    { key: 'modelConfigId', label: 'Model', format: modelLabel }
  ];

  // Reactive reads (not `form.state.values`) — a plain field access doesn't re-render this
  // component when a field changes, so the dirty bar / gear button would act on stale data.
  const values = useStore(form.store, (s) => s.values);
  const modelConfigId = values.modelConfigId;
  const [modelSettingsOpen, setModelSettingsOpen] = useState(false);

  const changedFields = (Object.keys(FIELD_LABELS) as (keyof AgentFormValues)[]).filter(
    (key) => (values[key] ?? '') !== (initialValues[key] ?? '')
  );
  const changedLabels = [
    ...changedFields.map((f) => FIELD_LABELS[f]),
    ...(sharedDirty ? ['Shared instructions'] : []),
    ...(guardrailsDirty ? ['Guardrails'] : []),
    ...(runtimeDirty ? ['Runtime'] : []),
    ...(replyChecksDirty ? ['Reply checks'] : [])
  ];
  const isDirty = changedLabels.length > 0;

  function discardChanges() {
    (Object.keys(initialValues) as (keyof AgentFormValues)[]).forEach((key) =>
      form.setFieldValue(key, initialValues[key])
    );
    setSharedText(initialShared);
    setGuardrailsText(initialGuardrails);
    setRuntimeForm(runtimeToForm(initialRuntime));
    setRuntimeErrors({});
    setPromptErrors({});
    setSaveError(null);
    setReplyChecksForm(guardrailsToForm(initialRuntime?.guardrails));
    setReplyCheckErrors({});
  }

  return {
    orgId,
    projectId,
    envId,
    agentId,
    modelConfigs,
    isCreate,
    router,
    queryClient,
    base,
    staleBaseInfo,
    setStaleBaseInfo,
    chatOpen,
    setChatOpen,
    chatComposerRef,
    removeDialogOpen,
    setRemoveDialogOpen,
    template,
    setTemplate,
    sharedText,
    setSharedText,
    guardrailsText,
    setGuardrailsText,
    runtimeForm,
    setRuntimeForm,
    runtimeErrors,
    setRuntimeErrors,
    promptErrors,
    saveError,
    setSaveError,
    replyChecksForm,
    setReplyChecksForm,
    replyCheckErrors,
    setReplyCheckErrors,
    environment,
    defaultEnvName,
    isMainAgent,
    parentAgentId,
    isSubagent,
    parentAgent,
    isPullRequestMode,
    branchName,
    isGitless,
    envLoaded,
    deleteAgent,
    conversationCountQuery,
    reachabilityQuery,
    instructionsSuggestions,
    keyNameById,
    initialValues,
    form,
    isPending,
    staleSaveFields,
    values,
    modelConfigId,
    modelSettingsOpen,
    setModelSettingsOpen,
    changedLabels,
    isDirty,
    discardChanges
  };
}

export type AgentFormController = ReturnType<typeof useAgentForm>;
