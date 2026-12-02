'use client';

import { useEffect, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import type { ColumnDef } from '@tanstack/react-table';
import { parseAsString, useQueryState } from 'nuqs';
import {
  Alert,
  AutoComplete,
  Button,
  Input,
  Modal,
  Select,
  Space,
  Tag,
  Tooltip,
  Typography
} from 'antd';
import { Icons } from '@/components/icons';
import { DataTable } from '@/components/platform/data-table/data-table';
import { DataTableColumnHeader } from '@/components/platform/data-table/data-table-column-header';
import {
  DataTableFilterSidebar,
  type FilterSidebarSection
} from '@/components/platform/data-table/data-table-filter-sidebar';
import { DataTableStatusBadge } from '@/components/platform/data-table/data-table-status-badge';
import { useDataTable } from '@/components/platform/data-table/use-data-table';
import { useDebounce } from '@/hooks/use-debounce';
import { agentToolGrantCandidatesQueryOptions, agentToolGrantsQueryOptions } from '../api/queries';
import { useReplaceAgentToolGrants } from '../api/mutations';
import { environmentVariablesQueryOptions } from '@/features/platform/environment-variables/api/queries';
import { stateVariablesQueryOptions } from '@/features/platform/state-variables/api/queries';
import type {
  EnvironmentVariable,
  StateVariableSummary,
  ToolGrantParamBinding,
  ToolGrantSummary,
  ToolGrantWriteRequest
} from '@/types/platform';
import { SYSTEM_VARIABLES } from '@/lib/system-variables';

const { Text, Title } = Typography;
const { TextArea } = Input;

const BINDING_SOURCE_OPTIONS = [
  { value: 'AGENT', label: 'Agent decides' },
  { value: 'STATE', label: 'State variable' },
  { value: 'GLOBAL', label: 'Global variable' },
  { value: 'SECRET', label: 'Secret variable' },
  { value: 'CALLER', label: 'Caller input' },
  { value: 'SYSTEM', label: 'System variable' }
];

/**
 * Best-effort text↔value coercion for `STATE`'s `fallback` literal — the input is always a plain
 * text box (per-type structured editors would be over-engineering for a "what if it's unset"
 * literal), but the stored value is coerced toward the parameter's own declared JSON-Schema type
 * so a number/boolean param doesn't end up bound to a string fallback where avoidable.
 */
function coerceFallbackInput(raw: string, paramType: string | undefined): unknown {
  if (raw === '') return undefined;
  if (paramType === 'number' || paramType === 'integer') {
    const n = Number(raw);
    return Number.isNaN(n) ? raw : n;
  }
  if (paramType === 'boolean') {
    if (raw === 'true') return true;
    if (raw === 'false') return false;
  }
  return raw;
}

function fallbackToInputText(fallback: unknown): string {
  return fallback === undefined || fallback === null ? '' : String(fallback);
}

/** One parameter's binding-source picker (+ the lookup-key/fallback inputs that source needs). */
function ParamBindingRow({
  paramName,
  paramSchema,
  binding,
  variables,
  stateVariables,
  onChange
}: {
  paramName: string;
  paramSchema?: { type?: string; description?: string };
  binding: ToolGrantParamBinding | undefined;
  variables: EnvironmentVariable[];
  stateVariables: StateVariableSummary[];
  onChange: (next: ToolGrantParamBinding | undefined) => void;
}) {
  const source = binding?.source ?? 'AGENT';

  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
      <div style={{ minWidth: 160, display: 'flex', alignItems: 'center', gap: 4 }}>
        <Text className='font-mono text-xs'>{paramName}</Text>
        {paramSchema?.type && (
          <Tag style={{ fontSize: 'var(--font-size-2xs)', lineHeight: '14px', padding: '0 4px', margin: 0 }}>
            {paramSchema.type}
          </Tag>
        )}
        {paramSchema?.description && (
          <Tooltip title={paramSchema.description}>
            <Icons.info size={11} style={{ color: 'var(--ant-color-text-tertiary)' }} />
          </Tooltip>
        )}
      </div>
      <Select
        size='small'
        style={{ width: 160 }}
        value={source}
        onChange={(value) => {
          if (value === 'AGENT') {
            onChange(undefined);
            return;
          }
          onChange({ source: value as ToolGrantParamBinding['source'] });
        }}
        options={BINDING_SOURCE_OPTIONS}
      />
      {source === 'STATE' && (
        <>
          <AutoComplete
            size='small'
            style={{ width: 180 }}
            options={stateVariables.map((v) => ({
              value: v.key,
              label: v.description ? `${v.key} — ${v.description}` : v.key
            }))}
            value={binding?.stateKey ?? ''}
            onChange={(value) => onChange({ ...binding, source: 'STATE', stateKey: value })}
            placeholder='conversation state key'
          />
          <Tooltip title="Used if the state key above is unset when this tool runs — the LLM's own argument still wins over neither.">
            <Input
              size='small'
              // `backgroundColor`/`color` pinned explicitly (rather than left to antd's own
              // `.ant-input-outlined:focus` rule) because this Input's generated `--ant-input-
              // active-bg` cssVar token resolves to white while `--ant-color-text` stays white too
              // — a real, reproducible bug: type into this field and the text is invisible
              // (white-on-white) the whole time it's focused. Confirmed via computed styles this
              // isn't a general antd/LobeHub dark-theme issue (the sibling `AutoComplete` above and
              // the description-override `TextArea` both resolve their focus background correctly
              // from `--ant-color-bg-container`) — narrow enough to just pin these two tokens to
              // the vars that *do* resolve correctly rather than chase the root cause through
              // antd's per-component cssVar generation.
              style={{
                width: 140,
                backgroundColor: 'var(--ant-color-bg-container)',
                color: 'var(--ant-color-text)'
              }}
              placeholder='fallback (optional)'
              value={fallbackToInputText(binding?.fallback)}
              onChange={(e) =>
                onChange({
                  ...binding,
                  source: 'STATE',
                  fallback: coerceFallbackInput(e.target.value, paramSchema?.type)
                })
              }
            />
          </Tooltip>
        </>
      )}
      {(source === 'GLOBAL' || source === 'SECRET') && (
        <AutoComplete
          size='small'
          style={{ width: 180 }}
          options={variables
            .filter((v) => (source === 'SECRET' ? v.isSecret : true))
            .map((v) => ({ value: v.key }))}
          value={binding?.varKey ?? ''}
          onChange={(value) => onChange({ source, varKey: value })}
          placeholder={source === 'SECRET' ? 'secret variable key' : 'variable key'}
        />
      )}
      {source === 'SYSTEM' && (
        <Tooltip title='Read-only system.* value, computed fresh for every call (e.g. vf_now, vf_date, turn).'>
          <Select
            size='small'
            style={{ width: 180 }}
            value={binding?.key ?? undefined}
            onChange={(value) => onChange({ source: 'SYSTEM', key: value })}
            placeholder='system variable'
            options={SYSTEM_VARIABLES.map((v) => ({ value: v.name, label: `system.${v.name}`, title: v.description }))}
          />
        </Tooltip>
      )}
      {source === 'CALLER' && (
        <Tooltip title='Available keys: "message" (direct chat turns) or "task" (delegated turns) — the only two buckets the backend currently populates, not a general caller-input system.'>
          <Input
            size='small'
            // Same white-on-white-while-focused bug as the STATE fallback Input above — see that
            // one's comment for the full writeup. Same fix.
            style={{
              width: 180,
              backgroundColor: 'var(--ant-color-bg-container)',
              color: 'var(--ant-color-text)'
            }}
            placeholder='"message" or "task"'
            value={binding?.key ?? ''}
            onChange={(e) => onChange({ source: 'CALLER', key: e.target.value })}
          />
        </Tooltip>
      )}
    </div>
  );
}

/** Does this grant carry any customization at all — drives the list table's "Customized" badge. */
function isGrantCustomized(grant: ToolGrantSummary) {
  return grant.descriptionOverride !== null || Object.keys(grant.paramBindings).length > 0;
}

/**
 * Wide (960px) details modal for ONE tool grant — progressive disclosure: the outer list (a plain,
 * scannable `Table`) only shows slug/kind/whether it's customized; this modal is where the actual
 * per-grant description-override and per-parameter binding controls live, since putting them
 * inline in the list makes it unscannable. Edits are buffered locally and only pushed
 * into the outer draft (`onSave`) when the user clicks Save — Cancel/close-without-saving discards
 * them, same as any other confirm-to-commit dialog in this app.
 */
export function ToolGrantDetailsModal({
  grant,
  variables,
  stateVariables,
  open,
  onClose,
  onSave
}: {
  grant: ToolGrantSummary | null;
  variables: EnvironmentVariable[];
  stateVariables: StateVariableSummary[];
  open: boolean;
  onClose: () => void;
  onSave: (updated: ToolGrantSummary) => void;
}) {
  const [descriptionOverride, setDescriptionOverride] = useState<string | null>(null);
  const [paramBindings, setParamBindings] = useState<Record<string, ToolGrantParamBinding>>({});

  // Re-seed local draft state whenever a (different) grant is opened.
  useEffect(() => {
    if (grant) {
      setDescriptionOverride(grant.descriptionOverride);
      setParamBindings(grant.paramBindings);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- re-seed keyed on identity, not every field change.
  }, [grant?.id]);

  if (!grant) return null;

  const properties = grant.jsonSchema?.properties ?? {};
  const paramNames = Object.keys(properties);
  const descriptionValue = descriptionOverride ?? grant.description;

  function handleDescriptionInputChange(value: string) {
    setDescriptionOverride(value === grant!.description ? null : value);
  }

  function handleParamChange(paramName: string, next: ToolGrantParamBinding | undefined) {
    setParamBindings((current) => {
      const updated = { ...current };
      if (next) {
        updated[paramName] = next;
      } else {
        delete updated[paramName];
      }
      return updated;
    });
  }

  function handleSave() {
    onSave({ ...grant!, descriptionOverride, paramBindings });
    onClose();
  }

  return (
    <Modal
      open={open}
      onCancel={onClose}
      width={960}
      title={
        <Space size={8}>
          <Text strong className='font-mono'>
            {grant.slug}
          </Text>
          <Tag style={{ margin: 0 }}>{grant.kind}</Tag>
        </Space>
      }
      footer={[
        <Button key='cancel' onClick={onClose}>
          Cancel
        </Button>,
        <Button key='save' type='primary' onClick={handleSave}>
          Save
        </Button>
      ]}
    >
      <div style={{ marginBottom: 12 }}>
        <Text type='secondary' style={{ fontSize: 'var(--font-size-xs)' }}>
          Base description
        </Text>
        <div>
          <Text>{grant.description}</Text>
        </div>
      </div>

      <div style={{ marginBottom: 16 }}>
        <Text type='secondary' style={{ fontSize: 'var(--font-size-xs)' }}>
          Description override for this grant — leave it matching the base text above for no
          override.
        </Text>
        <TextArea
          rows={2}
          value={descriptionValue}
          onChange={(e) => handleDescriptionInputChange(e.target.value)}
        />
      </div>

      <div>
        <Text type='secondary' style={{ fontSize: 'var(--font-size-xs)' }}>
          Parameters
        </Text>
        {paramNames.length > 0 ? (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 8, marginTop: 8 }}>
            {paramNames.map((name) => (
              <ParamBindingRow
                key={name}
                paramName={name}
                paramSchema={properties[name]}
                binding={paramBindings[name]}
                variables={variables}
                stateVariables={stateVariables}
                onChange={(next) => handleParamChange(name, next)}
              />
            ))}
          </div>
        ) : (
          <div>
            <Text type='secondary' style={{ fontSize: 'var(--font-size-xs)' }}>
              This tool takes no parameters.
            </Text>
          </div>
        )}
      </div>
    </Modal>
  );
}

/** Order-independent serialization of a grant set's meaningful fields, for the "is this dirty?" check below. */
function canonicalizeGrants(grants: ToolGrantSummary[]) {
  return JSON.stringify(
    grants
      .map((g) => ({
        id: g.id,
        descriptionOverride: g.descriptionOverride,
        paramBindings: g.paramBindings
      }))
      .toSorted((a, b) => a.id.localeCompare(b.id))
  );
}

/**
 * Per-tool add/remove list — replaces the old `ToolAccessEditor`'s single bulk multi-`Select`
 * (`subagent-row-detail.tsx`, removed). Each granted tool is independently configurable
 * (description override + per-parameter binding source), matching the richer `ToolSummary`/
 * `ReplaceToolGrantsRequest` contract. Kept as a plain (non-suspense) `useQuery`, same as the old
 * editor — an agent whose tools fail to load shouldn't take down the rest of the page it's embedded
 * in.
 *
 * Nothing about this is subagent-specific (it operates on "whichever agent's tool grants" via a
 * plain `agentId`), so it's shared: `agents/subagents/components/subagent-detail-view.tsx` renders
 * it for a subagent's own tool access, and `agent-form.tsx`'s right rail renders it for the agent
 * being edited directly (including the environment's main agent).
 */
export function ToolAccessSection({
  envId,
  agentId,
  agentName
}: {
  envId: string;
  agentId: string;
  agentName: string;
}) {
  const grantedQuery = useQuery(agentToolGrantsQueryOptions(envId, agentId));
  const candidatesQuery = useQuery(agentToolGrantCandidatesQueryOptions(envId, agentId));
  const variablesQuery = useQuery(environmentVariablesQueryOptions(envId));
  // Not (yet) fatal if this 404s — a parallel backend pass is still landing this endpoint; the
  // "State variable" picker below just falls back to free text when `stateVariables` is empty. See
  // `state-variables/api/service.ts`'s header comment.
  const stateVariablesQuery = useQuery(stateVariablesQueryOptions(envId));
  const replaceGrants = useReplaceAgentToolGrants(envId, agentId);

  const [draftGrants, setDraftGrants] = useState<ToolGrantSummary[] | null>(null);
  const [detailsToolId, setDetailsToolId] = useState<string | null>(null);

  const granted = grantedQuery.data ?? [];
  const candidates = candidatesQuery.data ?? [];
  const variables = variablesQuery.data ?? [];
  const stateVariables = stateVariablesQuery.data ?? [];

  const effectiveGrants = draftGrants ?? granted;

  // `grants_q` — this section can coexist on a page with other URL state elsewhere in this app's
  // subagent detail routes; a distinct search-param name avoids any future collision the same way
  // `sortParamKey` below avoids one for sort (see `use-data-table.ts`'s header comment).
  const [search, setSearch] = useQueryState('grants_q', parseAsString.withDefault(''));
  const debouncedSearch = useDebounce(search, 300);

  const dirty =
    draftGrants !== null && canonicalizeGrants(draftGrants) !== canonicalizeGrants(granted);

  function updateDraft(updater: (current: ToolGrantSummary[]) => ToolGrantSummary[]) {
    setDraftGrants(updater(draftGrants ?? granted));
  }

  function handleAddTool(toolId: string) {
    const candidate = candidates.find((c) => c.id === toolId);
    if (!candidate) return;
    updateDraft((current) => [
      ...current,
      { ...candidate, descriptionOverride: null, paramBindings: {} }
    ]);
  }

  function handleRemoveTool(toolId: string) {
    updateDraft((current) => current.filter((g) => g.id !== toolId));
  }

  /** Commits one grant's edited details (description override + param bindings) from the modal into the draft. */
  function handleSaveGrantDetails(updated: ToolGrantSummary) {
    updateDraft((current) => current.map((g) => (g.id === updated.id ? updated : g)));
  }

  function handleSave() {
    const grants: ToolGrantWriteRequest[] = effectiveGrants.map((g) => ({
      toolId: g.id,
      constraints: { descriptionOverride: g.descriptionOverride, paramBindings: g.paramBindings }
    }));
    replaceGrants.mutate(grants, { onSuccess: () => setDraftGrants(null) });
  }

  const availableCandidates = candidates.filter((c) => !effectiveGrants.some((g) => g.id === c.id));
  const detailsGrant = effectiveGrants.find((g) => g.id === detailsToolId) ?? null;

  const grantColumns: ColumnDef<ToolGrantSummary>[] = [
    {
      accessorKey: 'slug',
      header: ({ column }) => <DataTableColumnHeader column={column} title='Tool' />,
      cell: ({ row }) => (
        <Space size={6}>
          <Text strong className='font-mono'>
            {row.original.slug}
          </Text>
          <Tag style={{ margin: 0 }}>{row.original.kind}</Tag>
        </Space>
      )
    },
    {
      id: 'customized',
      header: ({ column }) => <DataTableColumnHeader column={column} title='Customized' />,
      sortingFn: (a, b) =>
        Number(isGrantCustomized(a.original)) - Number(isGrantCustomized(b.original)),
      cell: ({ row }) =>
        isGrantCustomized(row.original) ? (
          <DataTableStatusBadge tone='primary'>
            <span className='font-mono'>Customized</span>
          </DataTableStatusBadge>
        ) : (
          <Text type='secondary' style={{ fontSize: 'var(--font-size-xs)' }}>
            —
          </Text>
        )
    },
    {
      id: 'actions',
      header: '',
      enableSorting: false,
      enableHiding: false,
      cell: ({ row }) => (
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'flex-end' }}>
          <Icons.trash
            size={16}
            role='button'
            aria-label={`Remove ${row.original.slug}`}
            style={{ cursor: 'pointer', color: 'var(--ant-color-text-tertiary)' }}
            onClick={(e) => {
              e.stopPropagation();
              handleRemoveTool(row.original.id);
            }}
          />
        </div>
      )
    }
  ];

  const { table: grantsTable } = useDataTable({
    data: effectiveGrants,
    columns: grantColumns,
    globalFilter: debouncedSearch,
    columnIds: ['slug', 'customized'],
    sortParamKey: 'grants_sort'
  });

  const [showGrantsSidebar, setShowGrantsSidebar] = useState(true);

  // Only filter here is free-text search by tool slug — single-`custom`-section sidebar, same
  // treatment as the other data tables. Gated on the same `effectiveGrants.length > 4`
  // threshold the old toolbar used.
  const grantsSections: FilterSidebarSection[] = [
    {
      type: 'custom',
      id: 'search',
      title: 'Search',
      content: (
        <Input
          placeholder='Search tools…'
          value={search}
          onChange={(e) => void setSearch(e.target.value || null)}
        />
      )
    }
  ];

  const filteredGrantsCount = grantsTable.getFilteredRowModel().rows.length;
  const totalGrantsCount = effectiveGrants.length;

  return (
    <div>
      <Title level={5} style={{ margin: 0, marginBottom: 4 }}>
        Tools it can use
      </Title>
      <Text type='secondary' style={{ fontSize: 'var(--font-size-xs)' }}>
        {agentName}&apos;s own granted tools — the same set it would have if chatted with directly,
        not a delegation-specific subset. Each grant can override the tool&apos;s description and
        bind its parameters to a conversation-state key (with an optional fallback), an environment
        variable, a secret variable, or the caller&apos;s own input.
      </Text>

      {grantedQuery.isError || candidatesQuery.isError ? (
        <Alert
          type='error'
          showIcon
          style={{ marginTop: 12 }}
          message="Couldn't load this agent's tools."
        />
      ) : (
        <>
          <div style={{ marginTop: 12, display: 'flex', gap: 16 }}>
            {effectiveGrants.length > 4 && showGrantsSidebar && (
              <div style={{ width: 240, flexShrink: 0 }}>
                <div className='mb-2 px-1 text-sm font-semibold'>Filters</div>
                <DataTableFilterSidebar sections={grantsSections} />
              </div>
            )}
            <div
              style={{
                width: 'fit-content',
                maxWidth: '100%',
                display: 'flex',
                flexDirection: 'column',
                gap: 12
              }}
            >
              {effectiveGrants.length > 4 && (
                <Space size={8}>
                  <Button
                    size='small'
                    icon={<Icons.panelLeft size={14} />}
                    onClick={() => setShowGrantsSidebar((v) => !v)}
                  >
                    {showGrantsSidebar ? 'Hide Controls' : 'Show Controls'}
                  </Button>
                  <Text type='secondary' style={{ fontSize: 'var(--font-size-xs)' }}>
                    {filteredGrantsCount} of {totalGrantsCount} row(s) filtered
                  </Text>
                </Space>
              )}
              <DataTable
                table={grantsTable}
                loading={grantedQuery.isLoading || candidatesQuery.isLoading}
                onRowClick={(row) => setDetailsToolId(row.id)}
                hasActiveFilters={debouncedSearch.length > 0}
                emptyState={{ title: 'No tools granted yet.' }}
                filteredEmptyState={{
                  title: 'No tools match your search',
                  description: 'Try a different search term.'
                }}
              />
            </div>
          </div>

          {!grantedQuery.isLoading && !candidatesQuery.isLoading && (
            <>
              <div
                style={{
                  marginTop: 12,
                  border: '1px solid var(--ant-color-border)',
                  borderRadius: 'var(--radius-input)',
                  padding: 16,
                  maxWidth: 720
                }}
              >
                <div
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: 6,
                    fontWeight: 500,
                    marginBottom: 8
                  }}
                >
                  <Icons.add size={16} />
                  Add tool
                </div>
                {availableCandidates.length > 0 ? (
                  <Select
                    style={{ width: 280 }}
                    placeholder='Choose a tool to add…'
                    value={null}
                    onChange={handleAddTool}
                    options={availableCandidates.map((tool) => ({
                      value: tool.id,
                      label: tool.slug
                    }))}
                    optionFilterProp='label'
                  />
                ) : (
                  <Text type='secondary'>No more tools to add in this environment.</Text>
                )}
              </div>

              <Button
                type='primary'
                size='small'
                icon={<Icons.check size={14} />}
                style={{ marginTop: 12 }}
                disabled={!dirty}
                loading={replaceGrants.isPending}
                onClick={handleSave}
              >
                Save tool access
              </Button>

              <ToolGrantDetailsModal
                grant={detailsGrant}
                variables={variables}
                stateVariables={stateVariables}
                open={detailsGrant !== null}
                onClose={() => setDetailsToolId(null)}
                onSave={handleSaveGrantDetails}
              />
            </>
          )}
        </>
      )}
    </div>
  );
}
