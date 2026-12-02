'use client';

import type * as React from 'react';
import { useState } from 'react';
import Link from 'next/link';
import { useQuery } from '@tanstack/react-query';
import { toast } from 'sonner';
import { Alert, Dropdown, Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import { AlertModal } from '@/components/modal/alert-modal';
import { PanelCard, TextLink } from '../components/list-primitives';
import { subagentCandidatesQueryOptions, subagentsQueryOptions } from '../subagents/api/queries';
import { environmentQueryOptions } from '@/features/platform/environments/api/queries';
import {
  useRemoveSubagent,
  useUpsertSubagent,
  type UpsertSubagentInput
} from '../subagents/api/mutations';
import { SubagentConditionsModal } from '../subagents/components/subagent-conditions-modal';
import type { SubagentEdgeView } from '@/types/platform';

/** The three edge permission flags as the design's ✓-chips (success when on, struck neutral when off). */
export function PermissionChips({ edge }: { edge: Pick<SubagentEdgeView, 'canDelegate' | 'canReadOutput' | 'isVisible'> }) {
  const flags = [
    { on: edge.canDelegate, label: 'Can delegate' },
    { on: edge.canReadOutput, label: 'Reads output' },
    { on: edge.isVisible, label: 'Visible' }
  ];
  return (
    <div className='flex flex-wrap gap-1.5'>
      {flags.map((f) => (
        <span
          key={f.label}
          className={cn(
            'rounded-tag px-[7px] py-0.5 text-label',
            f.on ? 'bg-success-soft text-success-text' : 'bg-surface-sunken text-ink-4 line-through'
          )}
        >
          {f.on && '✓ '}
          {f.label}
        </span>
      ))}
    </div>
  );
}

/**
 * "Subagents" card in the agent editor's right column. Renders its own `SectionCard` so
 * the "+ Add" header action can open the candidate menu. Each edge row: child name + mono slug +
 * "Open" (the full `subagents/[childAgentId]` detail page), permission ✓-chips, the edge's entry
 * condition as a "Delegate when …" note (when set), and Customize (→ `SubagentConditionsModal`:
 * conditions + flags) / remove (confirm) actions.
 *
 * Reuses the exact `useUpsertSubagent`/`useRemoveSubagent` mutations (with their optimistic
 * update/rollback) the full `subagents-view.tsx` page uses — nothing here is re-implemented.
 */
export function SubagentsPanel({
  orgId,
  projectId,
  envId,
  agentId,
  agentName,
  title = 'Subagents'
}: {
  /** Card title — the subagent detail page uses "Its own subagents". */
  title?: React.ReactNode;
  orgId: string;
  projectId: string;
  envId: string;
  agentId: string;
  agentName: string;
}) {
  const subagentsQuery = useQuery(subagentsQueryOptions(envId, agentId));
  const candidatesQuery = useQuery(subagentCandidatesQueryOptions(envId, agentId));
  const upsertSubagent = useUpsertSubagent(envId, agentId);
  const removeSubagent = useRemoveSubagent(envId, agentId);

  const [pendingRemoval, setPendingRemoval] = useState<SubagentEdgeView | null>(null);
  const [customizingEdge, setCustomizingEdge] = useState<SubagentEdgeView | null>(null);

  const subagents = subagentsQuery.data ?? [];
  const candidates = candidatesQuery.data ?? [];
  // The empty state suggests one concrete candidate — never the environment's main agent (it's the
  // root every delegation chain starts from, so wiring it in as a child is almost never intended).
  const { data: environment } = useQuery(environmentQueryOptions(envId));
  const suggested = candidates.find((c) => c.id !== environment?.mainAgentId) ?? null;
  const agentBase = `/orgs/${orgId}/projects/${projectId}/env/${envId}/agents/${agentId}`;

  function handleAdd(candidateId: string) {
    const candidate = candidates.find((c) => c.id === candidateId);
    if (!candidate) return;
    const input: UpsertSubagentInput = {
      childAgentId: candidate.id,
      childName: candidate.name,
      childSlug: candidate.slug,
      canDelegate: true,
      canReadOutput: true,
      isVisible: true,
      entryCondition: '',
      exitCondition: ''
    };
    // Immediate write (subagent edges are plain Postgres, not part of the git-backed definition) —
    // confirmed with a toast so it's obvious nothing waits for Save.
    upsertSubagent.mutate(input, {
      onSuccess: () => toast.success(`Added ${candidate.name} as a subagent`),
      onError: () => toast.error("Couldn't add the subagent. Try again.")
    });
  }

  function handleConfirmRemove() {
    if (!pendingRemoval) return;
    const removedName = pendingRemoval.childName;
    removeSubagent.mutate(pendingRemoval.childAgentId, {
      onSuccess: () => toast.success(`Removed ${removedName}`),
      onError: () => toast.error("Couldn't remove the subagent. Try again."),
      onSettled: () => setPendingRemoval(null)
    });
  }

  const addAction = (
    <>
      <Dropdown
        trigger={['click']}
        disabled={candidates.length === 0}
        menu={{
          onClick: ({ key }) => handleAdd(key),
          items: candidates.map((c) => ({
            key: c.id,
            label: (
              <span className='flex items-center gap-2'>
                {c.name}
                <span className='text-ink-5 font-mono text-caption'>{c.slug}</span>
              </span>
            )
          }))
        }}
      >
        <span>
          <TextLink disabled={candidates.length === 0 || upsertSubagent.isPending}>+ Add</TextLink>
        </span>
      </Dropdown>
    </>
  );

  return (
    <PanelCard title={title} action={addAction} flush>
      {subagentsQuery.isError || candidatesQuery.isError ? (
        <div className='p-5'>
          <Alert type='error' showIcon message="Couldn't load this agent's subagents." />
        </div>
      ) : subagentsQuery.isLoading ? (
        <div className='p-5'>
          <Skeleton active paragraph={{ rows: 1 }} title={false} />
        </div>
      ) : subagents.length === 0 ? (
        <p className='text-ink-3 flex items-center gap-2.5 px-5 py-3.5 text-body'>
          <Icons.addLink size={18} className='text-ink-6 shrink-0' />
          {suggested
            ? `None yet. Add ${suggested.name} to hand off from here.`
            : 'None yet. No other agents in this environment to delegate to.'}
        </p>
      ) : (
        <ul className='divide-surface-sunken divide-y'>
          {subagents.map((edge) => (
            <li key={edge.childAgentId} className='flex flex-col gap-2.5 px-5 py-3.5'>
              <div className='flex items-center gap-2'>
                <span className='text-ink text-body font-medium'>{edge.childName}</span>
                <span className='text-ink-5 font-mono text-caption'>{edge.childSlug}</span>
                <span className='ml-auto flex items-center gap-3 text-xs'>
                  <TextLink onClick={() => setCustomizingEdge(edge)}>Customize</TextLink>
                  <Link
                    href={`${agentBase}/subagents/${edge.childAgentId}`}
                    className='text-primary hover:text-primary-hover hover:underline'
                    aria-label={`Open ${edge.childName}'s subagent detail`}
                  >
                    Open
                  </Link>
                  <button
                    type='button'
                    aria-label={`Remove ${edge.childName}`}
                    onClick={() => setPendingRemoval(edge)}
                    className='text-ink-5 hover:text-danger-text transition-colors'
                  >
                    <Icons.trash size={14} />
                  </button>
                </span>
              </div>
              <div className='flex flex-wrap items-center gap-1.5'>
                {edge.mode === 'TRANSFER' && (
                  <span className='bg-brand-soft text-brand-text rounded-tag px-[7px] py-0.5 text-label'>Transfer</span>
                )}
                <PermissionChips edge={edge} />
              </div>
              {edge.entryCondition && (
                <p className='bg-surface-subtle text-ink-3 rounded-nav px-2.5 py-2 text-xs leading-normal'>
                  <span className='text-ink-5'>{edge.mode === 'TRANSFER' ? 'Transfer when ' : 'Delegate when '}</span>
                  {edge.entryCondition}
                </p>
              )}
            </li>
          ))}
        </ul>
      )}

      <AlertModal
        isOpen={pendingRemoval !== null}
        onClose={() => setPendingRemoval(null)}
        onConfirm={handleConfirmRemove}
        loading={removeSubagent.isPending}
        title={`Remove ${pendingRemoval?.childName ?? 'this subagent'}?`}
        description={`This removes the subagent relationship. ${agentName} will no longer be able to delegate to or read output from ${pendingRemoval?.childName ?? 'it'}.`}
        confirmLabel='Remove'
      />

      <SubagentConditionsModal
        envId={envId}
        agentId={agentId}
        edge={customizingEdge}
        open={customizingEdge !== null}
        onClose={() => setCustomizingEdge(null)}
      />
    </PanelCard>
  );
}
