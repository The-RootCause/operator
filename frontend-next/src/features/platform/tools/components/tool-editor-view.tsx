'use client';

import { useIsGitlessProject } from '@/hooks/use-is-gitless-project';
import { Icons } from '@/components/icons';
import { Modal, Skeleton } from 'antd';
import { parseAsStringEnum, useQueryState } from 'nuqs';
import { Callout } from '@/components/platform/ds';
import { StaleSaveDialog } from '@/components/platform/stale-save-dialog';
import { buildVariableSuggestions } from '@/components/forms/fields/variable-autocomplete/variable-autocomplete';
import { environmentQueryOptions } from '@/features/platform/environments/api/queries';
import { environmentVariablesQueryOptions } from '@/features/platform/environment-variables/api/queries';
import { stateVariablesQueryOptions } from '@/features/platform/state-variables/api/queries';
import { useQuery } from '@tanstack/react-query';
import * as React from 'react';
import { toolQueryOptions } from '../api/queries';
import { getTool } from '../api/service';
import { ToolAccessPanel, useToolGrantees } from './request-tab-parts';
import { ToolRunPanel } from './tool-run-panel';
import { ToolRunsPanel, toolRunsQueryOptions, type RunsWindow } from './tool-runs-panel';
import { DeleteToolDialog } from './tool-editor/delete-tool-dialog';
import { HttpRequestTab } from './tool-editor/http-request-tab';
import type { RequestSection } from './tool-editor/http-request-section-card';
import { JavascriptCodeCard } from './tool-editor/javascript-code-card';
import { OverviewTab } from './tool-editor/overview-tab';
import { ParametersTab } from './tool-editor/parameters-tab';
import { ResponseTab } from './tool-editor/response-tab';
import { ToolCreateFooter, ToolDirtyBar } from './tool-editor/tool-editor-footer';
import { ToolEditorHeader } from './tool-editor/tool-editor-header';
import {
  buildImplementationBinding,
  buildToolParamBindings,
  changedSectionsOf,
  paramRowsToSchema,
  readSchemaPropertyNames,
  runsWindowSince,
  safeJson,
  schemaToParamRows,
  STALE_SAVE_FIELDS,
  TOOL_TABS,
  toolPassthroughBinding,
  toolSavePayload,
  toolToFormValues,
  type ToolTab
} from './tool-editor/tool-editor-utils';
import { useToolEditorForm } from './tool-editor/use-tool-editor-form';

/**
 * The tool editor — Request / Parameters / Runs tabs (2026-11 redesign, replacing
 * the earlier single-card editor). Full page at `tools/[toolId]` (`'new'` = create): a white header band
 * (kind icon tile, mono slug, sync status pill, description, Delete + Test run actions) with `SubNav`
 * tabs underneath, the active tab in the URL (`?tab=overview|request|parameters|runs`, via nuqs).
 *
 * - Overview: name (create only — it seeds the slug), description, kind, trigger guidance, file path.
 * - Request: per kind. HTTP → Endpoint (method + URL with `{{`-autocomplete + "Insert variable"),
 *   Headers, Body (type selector, JSON format action), Response mapping, plus a dark "Request
 *   template" preview of the current draft with `{{…}}` references highlighted — unresolved on
 *   purpose: resolution happens server-side at call time, Test run shows real values. JAVASCRIPT →
 *   the code editor. Other kinds have no editable binding (passed through unchanged on save).
 * - Parameters: the binding-source legend, the structured `ParamsBuilder` (name/type/description/
 *   required + per-param Agent/State+fallback/Global/Secret source) or the raw JSON Schema editor,
 *   and "What the model sees" — the draft's tool spec as `ToolSpecFactoryImpl` builds it (name =
 *   slug, non-AGENT-bound parameters removed; a per-agent grant can hide more).
 * - Runs: `ToolRunsPanel` over this tool's real call history (24h / 7d window).
 *
 * All four tabs share ONE TanStack form (unmounting a tab's fields keeps their values in the form
 * store). Saving is unchanged: one git-backed change proposal via `useSaveTool`/`useCreateTool` with
 * the stale-base (`sourceBlobSha`) 409 flow and its Refresh modal. The save lives in a dark
 * `StickyBar` shown only while the form differs from the loaded tool (naming which sections changed
 * and the environment's real write mode); create uses a plain Cancel/Create footer. The test-run
 * Modal (`ToolRunPanel`) and the Delete dialog with its blocking reachability gate are unchanged.
 *
 * The sections live in `./tool-editor/` (one component per tab/section, the form + submit flow in
 * `use-tool-editor-form.ts`, pure form<->wire helpers in `tool-editor-utils.ts`); this component
 * owns the page-level state (tab, runs window, modals) and the derived values shared across tabs.
 */
export function ToolEditorView({
  orgId,
  projectId,
  envId,
  toolId
}: {
  orgId: string;
  projectId: string;
  envId: string;
  toolId: string;
}) {
  const isCreate = toolId === 'new';
  const toolsListHref = `/orgs/${orgId}/projects/${projectId}/env/${envId}/tools`;

  const {
    data: tool,
    isLoading,
    refetch
  } = useQuery({
    ...toolQueryOptions(envId, toolId),
    enabled: !isCreate
  });
  const { data: environment } = useQuery(environmentQueryOptions(envId));
  const isPullRequestMode = environment?.writeMode === 'PULL_REQUEST';
  const branchName = environment?.branchName ?? environment?.name ?? 'this branch';
  // Built-in versioning (no repo): saves aren't commits, so the copy mustn't say so.
  const isGitless = useIsGitlessProject(projectId) === true;

  const [tab, setTab] = useQueryState(
    'tab',
    parseAsStringEnum<ToolTab>(TOOL_TABS).withDefault(isCreate ? 'overview' : 'request')
  );
  const [runsWindow, setRunsWindow] = React.useState<RunsWindow>('24h');
  const [requestSection, setRequestSection] = React.useState<RequestSection>('headers');
  const { grantees, loaded: granteesLoaded } = useToolGrantees(
    envId,
    isCreate ? undefined : toolId
  );
  // Fixed per window choice so the history query key is stable between renders.
  const runsSince = React.useMemo(() => runsWindowSince(runsWindow), [runsWindow]);
  const runsQuery = useQuery({
    ...toolRunsQueryOptions(envId, tool?.slug ?? '', runsSince),
    enabled: !isCreate && !!tool
  });

  const [runModalOpen, setRunModalOpen] = React.useState(false);
  const [removeDialogOpen, setRemoveDialogOpen] = React.useState(false);

  const {
    form,
    values,
    snapshot,
    passthroughBinding,
    applyValues,
    staleBaseInfo,
    setStaleBaseInfo,
    toggleAdvanced,
    formatJsonBody,
    isPending
  } = useToolEditorForm({
    envId,
    toolId,
    isCreate,
    tool,
    isPullRequestMode,
    toolsListHref,
    onMissingName: () => void setTab('overview')
  });
  const { kind, jsonSchemaText, httpUrl, params, paramBindings, useAdvancedSchema } = values;
  // Fetched once here so the inline `{{`-autocomplete has the list ready the instant the user types
  // (same cache entries `VariableReferenceHelper` uses), and to feed the Params builder's pickers.
  // `stateVariablesQueryOptions` has `retry: false` — a missing backend just leaves it undefined.
  const { data: environmentVariables } = useQuery(environmentVariablesQueryOptions(envId));
  const { data: stateVariables } = useQuery(stateVariablesQueryOptions(envId));

  if (!isCreate && (isLoading || !tool)) {
    return <Skeleton active paragraph={{ rows: 8 }} />;
  }

  const effectiveParams = useAdvancedSchema
    ? schemaToParamRows(JSON.parse(safeJson(jsonSchemaText)))
    : params;
  const inputNames = useAdvancedSchema
    ? readSchemaPropertyNames(jsonSchemaText)
    : params.map((p) => p.name).filter(Boolean);
  const variableSuggestions = buildVariableSuggestions(
    inputNames,
    environmentVariables,
    stateVariables
  );
  const currentImplementationBinding = buildImplementationBinding(kind, values, passthroughBinding);
  const currentParamBindings = buildToolParamBindings(paramBindings, effectiveParams);
  const envVarOptions = (environmentVariables ?? []).map((v) => ({
    key: v.key,
    isSecret: v.isSecret
  }));
  const stateVarOptions = (stateVariables ?? []).map((v) => ({
    key: v.key,
    description: v.description
  }));

  const changedSections = changedSectionsOf(values, snapshot);
  const isDirty = !isCreate && changedSections.length > 0;

  // "What the model sees" — mirrors `ToolSpecFactoryImpl`: name = slug, description (+ trigger
  // guidance, folded in server-side), and the schema minus every non-AGENT-bound parameter.
  const hiddenParams = new Set(Object.keys(currentParamBindings ?? {}));
  const visibleParams = effectiveParams.filter(
    (p) => p.name.trim() && !hiddenParams.has(p.name.trim())
  );
  const modelSpec = {
    name: tool?.slug ?? (values.name.trim() || 'new-tool'),
    parameters: paramRowsToSchema(visibleParams)
  };

  const paramCount = effectiveParams.filter((p) => p.name.trim()).length;
  const runCount = runsQuery.data?.length;

  return (
    <>
      <ToolEditorHeader
        tool={tool}
        isCreate={isCreate}
        kind={kind}
        httpUrl={httpUrl}
        name={values.name}
        description={values.description}
        tab={tab}
        onTabChange={(next) => void setTab(next)}
        paramCount={paramCount}
        runCount={runCount}
        granteeCount={granteesLoaded ? grantees.length : undefined}
        runsWindow={runsWindow}
        onRunsWindowChange={setRunsWindow}
        onDeleteClick={() => setRemoveDialogOpen(true)}
        onTestRunClick={() => setRunModalOpen(true)}
      />

      <form
        id='tool-editor-form'
        onSubmit={(e) => {
          e.preventDefault();
          form.handleSubmit();
        }}
      >
        {tab === 'overview' && (
          <OverviewTab form={form} isCreate={isCreate} filePath={tool?.filePath} />
        )}

        {tab === 'request' && kind === 'HTTP' && (
          <HttpRequestTab
            form={form}
            values={values}
            requestSection={requestSection}
            onRequestSectionChange={setRequestSection}
            onFormatJsonBody={formatJsonBody}
            variableSuggestions={variableSuggestions}
            inputNames={inputNames}
            environmentVariables={environmentVariables}
            envName={environment?.name ?? 'this environment'}
          />
        )}

        {tab === 'response' && kind === 'HTTP' && (
          <ResponseTab form={form} stateVarOptions={stateVarOptions} />
        )}

        {tab === 'response' && kind !== 'HTTP' && (
          <p className='text-ink-4 text-body'>
            Only HTTP tools map their response into conversation state.
          </p>
        )}

        {tab === 'access' && tool && (
          <ToolAccessPanel
            envId={envId}
            toolId={tool.id}
            agentsBase={`/orgs/${orgId}/projects/${projectId}/env/${envId}/agents`}
          />
        )}

        {tab === 'request' && kind === 'JAVASCRIPT' && (
          <JavascriptCodeCard
            form={form}
            envId={envId}
            inputNames={inputNames}
            variableSuggestions={variableSuggestions}
          />
        )}

        {tab === 'request' && kind !== 'HTTP' && kind !== 'JAVASCRIPT' && (
          <Callout tone='neutral' icon={<Icons.info size={16} />}>
            {kind} tools have no editable request here — their implementation binding is kept as-is
            when you save. Switch the kind on the Overview tab to configure an HTTP request or
            JavaScript code.
          </Callout>
        )}

        {tab === 'parameters' && (
          <ParametersTab
            form={form}
            params={params}
            paramBindings={paramBindings}
            useAdvancedSchema={useAdvancedSchema}
            onToggleAdvanced={toggleAdvanced}
            envVarOptions={envVarOptions}
            stateVarOptions={stateVarOptions}
            modelSpec={modelSpec}
            visibleParams={visibleParams}
          />
        )}
      </form>

      {tab === 'runs' && tool && (
        <ToolRunsPanel
          envId={envId}
          orgId={orgId}
          projectId={projectId}
          slug={tool.slug}
          since={runsSince}
          window={runsWindow}
        />
      )}

      {isCreate && tab !== 'runs' && (
        <ToolCreateFooter
          isPullRequestMode={isPullRequestMode}
          isGitless={isGitless}
          branchName={branchName}
          toolsListHref={toolsListHref}
          isPending={isPending}
          onSubmit={() => form.handleSubmit()}
        />
      )}

      {isDirty && (
        <ToolDirtyBar
          changedSections={changedSections}
          isPullRequestMode={isPullRequestMode}
          isGitless={isGitless}
          branchName={branchName}
          isPending={isPending}
          onDiscard={() => applyValues(snapshot)}
          onSubmit={() => form.handleSubmit()}
        />
      )}

      <Modal
        title='Test run'
        open={runModalOpen}
        onCancel={() => setRunModalOpen(false)}
        footer={null}
        width={600}
        destroyOnHidden
      >
        <ToolRunPanel
          envId={envId}
          kind={kind}
          jsonSchemaText={
            useAdvancedSchema ? jsonSchemaText : JSON.stringify(paramRowsToSchema(params))
          }
          implementationBinding={currentImplementationBinding}
          paramBindings={currentParamBindings}
        />
      </Modal>

      <StaleSaveDialog
        entityLabel='tool'
        conflict={staleBaseInfo}
        isGitless={isGitless}
        fields={STALE_SAVE_FIELDS}
        // Base and current go through the same form round-trip as the blocked edit, so a field the
        // form merely normalizes (e.g. an empty binding map) never shows up as a change.
        base={
          staleBaseInfo && tool ? toolSavePayload(snapshot, toolPassthroughBinding(tool)) : null
        }
        mine={staleBaseInfo?.mine ?? null}
        loadCurrent={async () => {
          // Straight from the service, not the query cache: updating the cached tool would
          // re-hydrate the form and wipe the edits this dialog is comparing.
          const current = await getTool(envId, toolId);
          return toolSavePayload(toolToFormValues(current), toolPassthroughBinding(current));
        }}
        onClose={() => setStaleBaseInfo(null)}
        onRefresh={() => {
          setStaleBaseInfo(null);
          void refetch();
        }}
      />

      {!isCreate && (
        <DeleteToolDialog
          orgId={orgId}
          projectId={projectId}
          envId={envId}
          toolId={toolId}
          slug={tool?.slug}
          toolsListHref={toolsListHref}
          open={removeDialogOpen}
          onOpenChange={setRemoveDialogOpen}
        />
      )}
    </>
  );
}
