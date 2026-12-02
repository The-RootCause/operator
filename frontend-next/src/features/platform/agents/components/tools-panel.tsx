'use client';

import type * as React from 'react';
import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { toast } from 'sonner';
import { Alert, Dropdown, Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import { PanelCard, TextLink } from './list-primitives';
import { agentToolGrantCandidatesQueryOptions, agentToolGrantsQueryOptions } from '../api/queries';
import { useReplaceAgentToolGrants } from '../api/mutations';
import { environmentVariablesQueryOptions } from '@/features/platform/environment-variables/api/queries';
import { stateVariablesQueryOptions } from '@/features/platform/state-variables/api/queries';
import { ToolGrantDetailsModal } from './tool-access-section';
import type { ToolGrantParamBinding, ToolGrantSummary, ToolGrantWriteRequest, ToolKind } from '@/types/platform';
import { ToolKindTile } from '@/features/platform/tools/components/tools-table';

/** "state.customer.email" / "vars.ORDERS_URL" / "agent decides" — the chip suffix for one grant-level binding. */
export function describeBinding(binding: ToolGrantParamBinding | undefined): string | null {
  if (!binding) return null;
  switch (binding.source) {
    case 'AGENT':
      return 'agent decides';
    case 'STATE':
      return binding.stateKey ? `state.${binding.stateKey}` : 'state';
    case 'GLOBAL':
      return binding.varKey ? `vars.${binding.varKey}` : 'variable';
    case 'SECRET':
      return binding.varKey ? `secret ${binding.varKey}` : 'secret';
    case 'CALLER':
      return binding.key ? `caller.${binding.key}` : 'caller';
    case 'SYSTEM':
      return binding.key ? `system.${binding.key}` : 'system';
    default:
      return null;
  }
}

const KIND_LABEL: Record<string, string> = {
  HTTP: 'HTTP',
  MCP_SERVER: 'MCP',
  JAVA_BEAN: 'Built-in',
  LANGCHAIN4J_BUILTIN: 'Built-in',
  JAVASCRIPT: 'JS'
};

/**
 * "Tools" card in the agent editor's right column. Renders its own `SectionCard` so the
 * "+ Grant tool" header action can open the candidate menu. Each granted tool is a row: mono slug +
 * kind pill, a "Customize" link (opens `ToolGrantDetailsModal` — description override + per-param
 * binding sources, shared with `tool-access-section.tsx`), a remove icon, and one chip per declared
 * parameter — "orderId · state.customer.email" when the grant overrides that parameter's source,
 * the bare name when it doesn't (the tool's own default binding then applies, which this grant
 * summary doesn't carry, so no source is claimed).
 *
 * Add/remove/customize all persist immediately via the real full-replace `PUT .../tool-grants`
 * (`useReplaceAgentToolGrants`) — unchanged from before the redesign.
 */
export function ToolsPanel({
  envId,
  agentId,
  title = 'Tools',
  compact = false
}: {
  envId: string;
  agentId: string;
  /** Card title — the subagent detail page uses "Tools it can use". */
  title?: React.ReactNode;
  /** The subagent detail page's one-line rows: slug + kind, "No overrides"/"N overrides", tune icon (→ Customize). */
  compact?: boolean;
}) {
  const grantedQuery = useQuery(agentToolGrantsQueryOptions(envId, agentId));
  const candidatesQuery = useQuery(agentToolGrantCandidatesQueryOptions(envId, agentId));
  const variablesQuery = useQuery(environmentVariablesQueryOptions(envId));
  const stateVariablesQuery = useQuery(stateVariablesQueryOptions(envId));
  const replaceGrants = useReplaceAgentToolGrants(envId, agentId);

  const [draftGrants, setDraftGrants] = useState<ToolGrantSummary[] | null>(null);
  const [detailsToolId, setDetailsToolId] = useState<string | null>(null);

  const granted = grantedQuery.data ?? [];
  const candidates = candidatesQuery.data ?? [];
  const variables = variablesQuery.data ?? [];
  const stateVariables = stateVariablesQuery.data ?? [];
  const effectiveGrants = draftGrants ?? granted;

  function handleAdd(toolId: string) {
    const candidate = candidates.find((c) => c.id === toolId);
    if (!candidate) return;
    const next = [...effectiveGrants, { ...candidate, descriptionOverride: null, paramBindings: {} }];
    setDraftGrants(next);
    saveImmediately(next, `Granted ${candidate.slug}`);
  }

  function handleRemove(toolId: string) {
    const removed = effectiveGrants.find((g) => g.id === toolId);
    const next = effectiveGrants.filter((g) => g.id !== toolId);
    setDraftGrants(next);
    saveImmediately(next, `Removed ${removed?.slug ?? 'tool'}`);
  }

  function handleSaveGrantDetails(updated: ToolGrantSummary) {
    const next = effectiveGrants.map((g) => (g.id === updated.id ? updated : g));
    setDraftGrants(next);
    saveImmediately(next, `Saved ${updated.slug} settings`);
  }

  /**
   * Add/remove/customize all write immediately (agent.yaml `tools:` — a commit, or a pull request
   * on a protected branch, separate from the editor's Save). The
   * agent editor says so above this card; each write confirms with a toast, and a failed one rolls
   * the optimistic draft back instead of silently showing a state that was never saved.
   */
  function saveImmediately(next: ToolGrantSummary[], successMessage: string) {
    const grants: ToolGrantWriteRequest[] = next.map((g) => ({
      toolId: g.id,
      constraints: { descriptionOverride: g.descriptionOverride, paramBindings: g.paramBindings }
    }));
    replaceGrants.mutate(grants, {
      onSuccess: () => {
        setDraftGrants(null);
        toast.success(successMessage);
      },
      onError: () => {
        setDraftGrants(null);
        toast.error("Couldn't update tool access. Try again.");
      }
    });
  }

  const availableCandidates = candidates.filter((c) => !effectiveGrants.some((g) => g.id === c.id));
  const detailsGrant = effectiveGrants.find((g) => g.id === detailsToolId) ?? null;

  const grantAction = (
    <Dropdown
      trigger={['click']}
      disabled={availableCandidates.length === 0}
      menu={{
        onClick: ({ key }) => handleAdd(key),
        items: availableCandidates.map((tool) => ({
          key: tool.id,
          label: <span className='font-mono text-meta'>{tool.slug}</span>
        }))
      }}
    >
      <span>
        <TextLink disabled={availableCandidates.length === 0 || replaceGrants.isPending}>
          {compact ? '+ Grant' : '+ Grant tool'}
        </TextLink>
      </span>
    </Dropdown>
  );

  return (
    <PanelCard title={title} action={grantAction} flush>
      {grantedQuery.isError || candidatesQuery.isError ? (
        <div className='p-5'>
          <Alert type='error' showIcon message="Couldn't load this agent's tools." />
        </div>
      ) : grantedQuery.isLoading || candidatesQuery.isLoading ? (
        <div className='p-5'>
          <Skeleton active paragraph={{ rows: 1 }} title={false} />
        </div>
      ) : effectiveGrants.length === 0 ? (
        <p className='text-ink-4 px-5 py-4 text-body'>
          {candidates.length === 0
            ? 'No tools in this environment yet.'
            : 'No tools granted yet — use “Grant tool” to give this agent one.'}
        </p>
      ) : (
        <ul className='divide-surface-sunken divide-y'>
          {effectiveGrants.map((grant) => {
            const paramNames = Object.keys(grant.jsonSchema?.properties ?? {});
            if (compact) {
              const overrides =
                Object.values(grant.paramBindings ?? {}).filter((b) => b && b.source !== 'AGENT').length +
                (grant.descriptionOverride ? 1 : 0);
              return (
                <li key={grant.id} className='flex items-center gap-2.5 px-5 py-3.5 text-body'>
                  <ToolKindTile kind={grant.kind as ToolKind} size={22} />
                  <span className='text-ink font-mono font-medium'>{grant.slug}</span>
                  <span className='bg-surface-sunken text-ink-2 rounded-tag px-1.5 py-px text-caption'>
                    {KIND_LABEL[grant.kind] ?? grant.kind}
                  </span>
                  <span className='text-ink-4 ml-auto text-xs'>
                    {overrides === 0 ? 'No overrides' : `${overrides} ${overrides === 1 ? 'override' : 'overrides'}`}
                  </span>
                  <button
                    type='button'
                    aria-label={`Customize ${grant.slug}`}
                    title='Customize'
                    onClick={() => setDetailsToolId(grant.id)}
                    className='text-ink-4 hover:text-ink flex transition-colors'
                  >
                    <Icons.adjustments size={18} />
                  </button>
                  <button
                    type='button'
                    aria-label={`Remove ${grant.slug}`}
                    title='Remove'
                    onClick={() => handleRemove(grant.id)}
                    className='text-ink-5 hover:text-danger-text flex transition-colors'
                  >
                    <Icons.trash size={14} />
                  </button>
                </li>
              );
            }
            return (
              <li key={grant.id} className='flex flex-col gap-2 px-5 py-3.5'>
                <div className='flex items-center gap-2'>
                  <ToolKindTile kind={grant.kind as ToolKind} size={20} />
                  <span className='text-ink font-mono text-body font-medium'>{grant.slug}</span>
                  <span className='bg-surface-sunken text-ink-2 rounded-tag px-1.5 py-px text-caption'>
                    {KIND_LABEL[grant.kind] ?? grant.kind}
                  </span>
                  {grant.descriptionOverride && (
                    <span className='bg-primary-soft text-primary-text hidden rounded-tag px-1.5 py-px text-caption xl:inline'>
                      custom description
                    </span>
                  )}
                  <span className='ml-auto flex items-center gap-3 text-xs'>
                    <TextLink onClick={() => setDetailsToolId(grant.id)}>Customize</TextLink>
                    <button
                      type='button'
                      aria-label={`Remove ${grant.slug}`}
                      onClick={() => handleRemove(grant.id)}
                      className='text-ink-5 hover:text-danger-text transition-colors'
                    >
                      <Icons.trash size={14} />
                    </button>
                  </span>
                </div>
                {paramNames.length > 0 && (
                  <div className='flex flex-wrap gap-1.5 text-label'>
                    {paramNames.map((name) => {
                      const source = describeBinding(grant.paramBindings?.[name]);
                      return (
                        <span key={name} className='border-border text-ink-2 rounded-tag border px-[7px] py-0.5'>
                          <span className='font-mono'>{name}</span>
                          {source && <> · {source}</>}
                        </span>
                      );
                    })}
                  </div>
                )}
              </li>
            );
          })}
        </ul>
      )}

      <ToolGrantDetailsModal
        grant={detailsGrant}
        variables={variables}
        stateVariables={stateVariables}
        open={detailsGrant !== null}
        onClose={() => setDetailsToolId(null)}
        onSave={handleSaveGrantDetails}
      />
    </PanelCard>
  );
}
