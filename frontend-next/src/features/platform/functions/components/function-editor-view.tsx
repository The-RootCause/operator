'use client';

/**
 * Function editor (`…/functions/new` and `…/functions/[functionId]`) — full page, like the tool
 * editor. Header band (tile, name, sync status, Definition | Runs tabs), then:
 *
 * - Definition: a Form ⇄ JSON toggle over the whole definition (two-way — JSON edits that parse are
 *   applied to the form; the package `yaml` isn't a dependency, so the code view is JSON), with
 *   Basics / Params / Triggers / Steps cards, beside the Test panel (stacked below it under `xl`).
 *   Structural checks run instantly (`validateForm`), the server's `POST …/functions/validate` runs
 *   debounced; both land inline by path.
 * - Runs: `FunctionRunsPanel` (existing functions only).
 *
 * Saving follows the platform's test-first rule: Save is enabled only once a test of the CURRENT
 * definition succeeded, and sends its `testRunId` (409 `test_required` clears it). Create/change are
 * git change proposals — a direct commit, or a pull request on a protected branch.
 */
import * as React from 'react';
import { useRouter } from 'next/navigation';
import { useQuery } from '@tanstack/react-query';
import { parseAsStringEnum, useQueryState } from 'nuqs';
import { Segmented, Skeleton } from 'antd';
import { toast } from 'sonner';
import { Icons } from '@/components/icons';
import { Callout } from '@/components/platform/ds';
import { environmentQueryOptions } from '@/features/platform/environments/api/queries';
import { agentModelOptionsQueryOptions } from '@/features/platform/agents/api/queries';
import { stateVariablesQueryOptions } from '@/features/platform/state-variables/api/queries';
import { toolsQueryOptions } from '@/features/platform/tools/api/queries';
import { isStaleBaseError } from '@/features/platform/tools/api/service';
import { isTestRequiredError } from '@/features/platform/connections/types';
import { useDebounce } from '@/hooks/use-debounce';
import { useIsGitlessProject } from '@/hooks/use-is-gitless-project';
import { getErrorMessage, mutationErrorMessage } from '@/lib/platform-api/errors';
import type { FunctionDefinition } from '@/types/platform';
import { useCreateFunction, useSaveFunction } from '../api/mutations';
import { functionQueryOptions } from '../api/queries';
import { validateFunction } from '../api/service';
import {
  definitionHash,
  definitionToForm,
  emptyForm,
  formToDefinition,
  validateForm,
  type FunctionForm
} from '../lib/definition';
import { FunctionRunsPanel } from './function-runs-panel';
import { TestPanel, testPasses, type TestState } from './test-panel';
import { SYSTEM_VARIABLE_CHIPS } from '@/lib/system-variables';
import { ModelIcon } from '@/components/icons/model-icon';
import { brandTitle } from '@/components/icons/brands';
import { BasicsSection } from './editor/basics-section';
import { DeleteFunctionDialog, StaleBaseModal } from './editor/editor-dialogs';
import { FunctionEditorHeader } from './editor/editor-header';
import { JsonSection } from './editor/json-section';
import { ParamsSection } from './editor/params-section';
import { FunctionSaveBar } from './editor/save-bar';
import { StepsSection } from './editor/steps-section';
import { TriggersSection } from './editor/triggers-section';
import {
  announceChange,
  groupIssues,
  IssueList,
  ValidationBadge,
  type EditorTab
} from './editor/shared';

export function FunctionEditorView({
  orgId,
  projectId,
  envId,
  functionId
}: {
  orgId: string;
  projectId: string;
  envId: string;
  functionId: string;
}) {
  const isCreate = functionId === 'new';
  const router = useRouter();
  const envBase = `/orgs/${orgId}/projects/${projectId}/env/${envId}`;
  const listHref = `${envBase}/functions`;

  const fnQuery = useQuery({ ...functionQueryOptions(envId, functionId), enabled: !isCreate });
  const fn = fnQuery.data;
  const { data: environment } = useQuery(environmentQueryOptions(envId));
  const isPullRequestMode = environment?.writeMode === 'PULL_REQUEST';
  const branchName = environment?.branchName ?? environment?.name ?? 'this branch';
  const isGitless = useIsGitlessProject(projectId) === true;

  const modelsQuery = useQuery(agentModelOptionsQueryOptions(projectId));
  const toolsQuery = useQuery(toolsQueryOptions(envId));
  const { data: stateVariables } = useQuery(stateVariablesQueryOptions(envId));

  const createFn = useCreateFunction(envId);
  const saveFn = useSaveFunction(envId, functionId);

  const [tab, setTab] = useQueryState(
    'tab',
    parseAsStringEnum<EditorTab>(['definition', 'runs']).withDefault('definition')
  );
  const [form, setForm] = React.useState<FunctionForm>(() =>
    isCreate ? emptyForm() : definitionToForm({ slug: '', steps: [] })
  );
  const [baseHash, setBaseHash] = React.useState<string | null>(null);
  const [slugTouched, setSlugTouched] = React.useState(!isCreate);
  const [mode, setMode] = React.useState<'form' | 'json'>('form');
  const [jsonText, setJsonText] = React.useState('');
  const [jsonError, setJsonError] = React.useState<string | null>(null);
  const [test, setTest] = React.useState<TestState | null>(null);
  const [staleOpen, setStaleOpen] = React.useState(false);
  const [deleteOpen, setDeleteOpen] = React.useState(false);

  // Hydrate from the loaded definition (and again after a direct save refetches it) — adjusted
  // during render against the last-hydrated object rather than in an effect.
  const [hydratedFrom, setHydratedFrom] = React.useState<typeof fn>(undefined);
  if (!isCreate && fn && fn !== hydratedFrom) {
    const next = definitionToForm(fn.definition);
    setHydratedFrom(fn);
    setForm(next);
    setBaseHash(definitionHash(formToDefinition(next)));
  }

  const definition = React.useMemo(() => formToDefinition(form), [form]);
  const hash = React.useMemo(() => definitionHash(definition), [definition]);
  const isDirty = isCreate || (baseHash !== null && hash !== baseHash);
  const localIssues = React.useMemo(() => validateForm(form), [form]);

  // Server-side validation, debounced.
  const debouncedDefinition = useDebounce(definition, 600);
  const debouncedHash = React.useMemo(
    () => definitionHash(debouncedDefinition),
    [debouncedDefinition]
  );
  const validateQuery = useQuery({
    queryKey: ['functions', 'validate', envId, debouncedHash],
    queryFn: () => validateFunction(envId, debouncedDefinition),
    enabled: tab === 'definition' && (isCreate || baseHash !== null),
    retry: false,
    staleTime: Infinity,
    placeholderData: (prev) => prev
  });
  const validating = validateQuery.isFetching || debouncedHash !== hash;
  const serverIssues =
    validateQuery.data && debouncedHash === hash ? validateQuery.data.errors : [];
  const issues = groupIssues([...localIssues, ...serverIssues], form);

  const passes = testPasses(test, hash);
  const isSaving = createFn.isPending || saveFn.isPending;

  // ---- form updates --------------------------------------------------------------------------
  const patch = (p: Partial<FunctionForm>) => setForm((f) => ({ ...f, ...p }));

  // ---- JSON code view --------------------------------------------------------------------------
  function switchMode(next: 'form' | 'json') {
    if (next === mode) return;
    if (next === 'json') {
      setJsonText(JSON.stringify(definition, null, 2));
      setJsonError(null);
    } else if (jsonError) {
      toast.error('Fix the JSON before switching back to the form.');
      return;
    }
    setMode(next);
  }
  function onJsonChange(text: string) {
    setJsonText(text);
    try {
      const parsed = JSON.parse(text) as unknown;
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed))
        throw new Error('The definition must be a JSON object.');
      if (!Array.isArray((parsed as { steps?: unknown }).steps))
        throw new Error('"steps" must be an array.');
      setForm(definitionToForm(parsed as FunctionDefinition));
      setJsonError(null);
    } catch (e) {
      setJsonError(e instanceof Error ? e.message : 'Invalid JSON');
    }
  }

  // ---- save / delete ---------------------------------------------------------------------------
  function onSaveError(err: unknown, fallback: string) {
    if (isTestRequiredError(err)) {
      setTest(null);
      toast.error(
        'This exact definition needs a passing test first — run the test again, then save.'
      );
    } else if (isStaleBaseError(err)) {
      setStaleOpen(true);
    } else {
      toast.error(getErrorMessage(err, mutationErrorMessage(err, fallback)));
    }
  }

  function save() {
    const testRunId = test?.run.testRunId;
    if (!passes || !testRunId) {
      toast.error('Run a successful test of this definition before saving.');
      return;
    }
    if (localIssues.length) {
      toast.error('Fix the highlighted issues first.');
      return;
    }
    if (isCreate) {
      createFn.mutate(
        { definition, testRunId },
        {
          onSuccess: (result) => {
            announceChange(result, 'Function created');
            router.push(result?.id ? `${listHref}/${result.id}` : listHref);
          },
          onError: (err) => onSaveError(err, "Couldn't create the function. Try again.")
        }
      );
      return;
    }
    saveFn.mutate(
      {
        definition,
        baseCommitSha: fn?.sourceBlobSha ?? fn?.sourceCommitSha ?? undefined,
        testRunId
      },
      {
        onSuccess: (result) =>
          announceChange(result, isGitless ? 'Function saved' : 'Function committed'),
        onError: (err) => onSaveError(err, "Couldn't save the function. Try again.")
      }
    );
  }

  // ---- context vars for templates ---------------------------------------------------------------
  const paramNames = form.params.map((p) => p.name.trim()).filter(Boolean);
  const stateKeys = (stateVariables ?? []).map((v) => `state.${v.key}`);
  const baseVars = [
    'transcript.text',
    'transcript.messages',
    'transcript.id',
    ...(stateKeys.length ? stateKeys : ['state.key']),
    ...paramNames.map((n) => `params.${n}`),
    'trigger.type',
    // Read-only, computed fresh for each run from the conversation clock.
    ...SYSTEM_VARIABLE_CHIPS
  ];
  const stepIds = form.steps.map((s) => s.id.trim()).filter(Boolean);

  const modelOptions = (modelsQuery.data ?? []).map((m) => ({
    value: m.id,
    title: `${m.modelName} ${m.provider}`,
    label: (
      <span className='flex items-center gap-2'>
        <ModelIcon model={m.modelName} provider={m.provider} size={16} variant='bare' />
        <span className='text-ink truncate'>{m.modelName}</span>
        <span className='text-ink-4 text-caption'>{brandTitle(m.provider)}</span>
      </span>
    )
  }));
  // Only HTTP and JavaScript tools are callable from a function (docs/functions.md "As built").
  const toolOptions = (toolsQuery.data ?? [])
    .filter((t) => t.kind === 'HTTP' || t.kind === 'JAVASCRIPT')
    .map((t) => ({
      value: t.slug,
      label: <span className='font-mono text-xs'>{t.slug}</span>
    }));

  if (!isCreate && fnQuery.isLoading) return <Skeleton active paragraph={{ rows: 10 }} />;
  if (!isCreate && fnQuery.error) {
    return (
      <Callout tone='danger'>
        {getErrorMessage(fnQuery.error, "Couldn't load this function.")}
      </Callout>
    );
  }

  async function loadLatest() {
    setStaleOpen(false);
    const { data } = await fnQuery.refetch();
    if (data) {
      const next = definitionToForm(data.definition);
      setForm(next);
      setBaseHash(definitionHash(formToDefinition(next)));
      setTest(null);
    }
  }

  return (
    <>
      <FunctionEditorHeader
        form={form}
        fn={fn}
        isCreate={isCreate}
        tab={tab}
        onTab={(t) => void setTab(t)}
        onDelete={() => setDeleteOpen(true)}
      />

      {tab === 'runs' && !isCreate ? (
        <FunctionRunsPanel
          envId={envId}
          functionId={functionId}
          conversationHref={(id) => `${envBase}/conversations/${id}`}
        />
      ) : (
        <div className='grid min-w-0 grid-cols-1 gap-5 xl:grid-cols-[minmax(0,1fr)_400px]'>
          <div className='flex min-w-0 flex-col gap-5'>
            <div className='flex flex-wrap items-center gap-3'>
              <Segmented
                value={mode}
                onChange={(v) => switchMode(v as 'form' | 'json')}
                options={[
                  { value: 'form', label: 'Form' },
                  { value: 'json', label: 'JSON' }
                ]}
              />
              <span className='flex-1' />
              <ValidationBadge
                validating={validating}
                count={issues.total}
                unavailable={validateQuery.isError}
              />
            </div>

            {issues.other.length > 0 && (
              <Callout tone='danger' icon={<Icons.alertCircle size={16} />}>
                <IssueList items={issues.other} />
              </Callout>
            )}

            {mode === 'json' ? (
              <JsonSection
                text={jsonText}
                error={jsonError}
                slug={form.slug}
                onChange={onJsonChange}
              />
            ) : (
              <>
                <BasicsSection
                  form={form}
                  fn={fn}
                  isCreate={isCreate}
                  slugTouched={slugTouched}
                  onSlugTouched={() => setSlugTouched(true)}
                  stepIds={stepIds}
                  issues={issues.basics}
                  patch={patch}
                />
                <ParamsSection form={form} issues={issues.params} patch={patch} />
                <TriggersSection form={form} issues={issues.triggers} patch={patch} />
                <StepsSection
                  form={form}
                  setForm={setForm}
                  stepIds={stepIds}
                  baseVars={baseVars}
                  stepIssues={issues.steps}
                  generalIssues={issues.stepsGeneral}
                  modelOptions={modelOptions}
                  modelsLoading={modelsQuery.isLoading}
                  toolOptions={toolOptions}
                  toolsLoading={toolsQuery.isLoading}
                />
              </>
            )}
          </div>

          <div className='min-w-0 xl:sticky xl:top-4 xl:self-start'>
            <TestPanel
              envId={envId}
              definition={definition}
              hash={hash}
              test={test}
              onTested={setTest}
              localIssueCount={localIssues.length + (jsonError ? 1 : 0)}
            />
          </div>
        </div>
      )}

      {tab === 'definition' && isDirty && (
        <FunctionSaveBar
          isCreate={isCreate}
          passes={passes}
          lastTestFailed={!!test && test.hash === hash}
          isPullRequestMode={isPullRequestMode}
          isGitless={isGitless}
          branchName={branchName}
          listHref={listHref}
          isSaving={isSaving}
          onDiscard={() => fn && setForm(definitionToForm(fn.definition))}
          onSave={save}
        />
      )}

      <StaleBaseModal
        open={staleOpen}
        branchName={branchName}
        onClose={() => setStaleOpen(false)}
        onLoadLatest={() => void loadLatest()}
      />

      {!isCreate && (
        <DeleteFunctionDialog
          envId={envId}
          functionId={functionId}
          fn={fn}
          branchName={branchName}
          isGitless={isGitless}
          listHref={listHref}
          open={deleteOpen}
          onOpenChange={setDeleteOpen}
        />
      )}
    </>
  );
}
