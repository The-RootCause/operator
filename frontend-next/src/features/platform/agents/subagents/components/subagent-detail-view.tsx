'use client';

import { useState } from 'react';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useSuspenseQuery } from '@tanstack/react-query';
import { Alert, Switch } from 'antd';
import { Icons } from '@/components/icons';
import { AlertModal } from '@/components/modal/alert-modal';
import { IconTile } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import { PanelCard } from '../../components/list-primitives';
import { agentQueryOptions } from '../../api/queries';
import { ToolsPanel } from '../../components/tools-panel';
import { SubagentsPanel } from '../../components/subagents-panel';
import { subagentsQueryOptions } from '../api/queries';
import { useRemoveSubagent, useUpsertSubagent } from '../api/mutations';
import { ConditionsEditor } from './conditions-editor';
import type { SubagentEdgeMode, SubagentEdgeView } from '@/types/platform';
import { SUBAGENT_MODE_HELP, SubagentModeControl } from './subagent-mode-control';

type Flag = 'canDelegate' | 'canReadOutput' | 'isVisible';

/**
 * One parent→child subagent relationship (2026-11 redesign), at its own route
 * (`.../agents/[agentId]/subagents/[childAgentId]`).
 *
 * Layout: back link to the parent's subagents list; header with the child's icon tile + name and a
 * "Parent → Child" path line, Edit agent (child's real editor) + "Remove from <parent>" (the real
 * `useRemoveSubagent`, confirm first, then back to the list); three permission cards (Can delegate /
 * Reads output / Visible to user), each a `Switch` writing the edge via `useUpsertSubagent` with the
 * edge's other fields unchanged (same optimistic mutation the list page's switches use); the
 * delegation-rules card (`ConditionsEditor` in `bare` mode — "Hand off when" = entryCondition,
 * "Done when" = exitCondition); then two cards side by side: the child's own tool grants
 * (`ToolsPanel`, immediate-save, same `ToolGrantDetailsModal` customize flow the old
 * `ToolAccessSection` table used) and the child's own subagents (`SubagentsPanel`).
 */
export function SubagentDetailView({
  orgId,
  projectId,
  envId,
  agentId,
  childAgentId
}: {
  orgId: string;
  projectId: string;
  envId: string;
  agentId: string;
  childAgentId: string;
}) {
  const router = useRouter();
  const { data: childAgent } = useSuspenseQuery(agentQueryOptions(envId, childAgentId));
  const { data: parentAgent } = useSuspenseQuery(agentQueryOptions(envId, agentId));
  // The parent's edge list — the only place this specific edge's conditions/flags live.
  const { data: parentSubagents } = useSuspenseQuery(subagentsQueryOptions(envId, agentId));
  const edge = parentSubagents.find((e) => e.childAgentId === childAgentId) ?? null;

  const upsertSubagent = useUpsertSubagent(envId, agentId);
  const removeSubagent = useRemoveSubagent(envId, agentId);
  const [confirmRemove, setConfirmRemove] = useState(false);

  const agentsBase = `/orgs/${orgId}/projects/${projectId}/env/${envId}/agents`;
  const subagentsListHref = `${agentsBase}/${agentId}/subagents`;
  const editAgentHref = `${agentsBase}/${childAgentId}`;

  function toggleFlag(current: SubagentEdgeView, flag: Flag, value: boolean) {
    upsertSubagent.mutate({
      childAgentId: current.childAgentId,
      canDelegate: current.canDelegate,
      canReadOutput: current.canReadOutput,
      isVisible: current.isVisible,
      entryCondition: current.entryCondition ?? '',
      exitCondition: current.exitCondition ?? '',
      [flag]: value
    });
  }

  function setMode(current: SubagentEdgeView, mode: SubagentEdgeMode) {
    upsertSubagent.mutate({
      childAgentId: current.childAgentId,
      canDelegate: current.canDelegate,
      canReadOutput: current.canReadOutput,
      isVisible: current.isVisible,
      entryCondition: current.entryCondition ?? '',
      exitCondition: current.exitCondition ?? '',
      mode
    });
  }

  const permissionCards: { flag: Flag; title: string; body: string; icon: React.ReactNode }[] = [
    {
      flag: 'canDelegate',
      title: 'Can delegate',
      body: `${parentAgent.name} can hand off the conversation to this agent.`,
      icon: <Icons.split size={22} />
    },
    {
      flag: 'canReadOutput',
      title: 'Reads output',
      body: `${parentAgent.name} sees this agent's reply before answering.`,
      icon: <Icons.eye size={22} />
    },
    {
      flag: 'isVisible',
      title: 'Visible to user',
      body: 'The chat shows when this agent is the one replying.',
      icon: <Icons.user size={22} />
    }
  ];

  const headerButton =
    'bg-card inline-flex h-[34px] shrink-0 items-center gap-1.5 rounded-button border px-3.5 text-body font-medium whitespace-nowrap transition-colors';

  return (
    <div className='-mt-1 flex flex-col gap-[18px]'>
      <Link href={subagentsListHref} className='text-ink-3 hover:text-ink inline-flex min-h-5 w-fit items-center gap-1.5 text-body'>
        <Icons.arrowLeft size={17} />
        {parentAgent.name}&apos;s subagents
      </Link>
      <div className='flex flex-wrap items-center justify-between gap-4'>
        <div className='flex min-w-0 items-center gap-3.5'>
          <IconTile tone='primary' size={44}>
            <Icons.agents size={24} />
          </IconTile>
          <div className='flex min-w-0 flex-col gap-1'>
            <h2 className='text-ink truncate text-3xl leading-none font-semibold tracking-tight'>{childAgent.name}</h2>
            <div className='text-ink-3 flex items-center gap-1.5 text-body'>
              <Icons.xray size={15} className='text-brand' />
              {parentAgent.name}
              <Icons.east size={14} />
              {childAgent.name}
            </div>
          </div>
        </div>
        <div className='flex shrink-0 items-center gap-2'>
          <Link href={editAgentHref} className={cn(headerButton, 'border-border-strong text-ink hover:text-ink hover:border-ink-6')}>
            <Icons.edit size={17} />
            Edit agent
          </Link>
          {edge && (
            <button
              type='button'
              onClick={() => setConfirmRemove(true)}
              className={cn(headerButton, 'border-danger-border text-destructive hover:bg-danger-soft')}
            >
              <Icons.linkOff size={17} />
              Remove from {parentAgent.name}
            </button>
          )}
        </div>
      </div>

      {edge ? (
        <>
          <div className='bg-card border-border flex flex-wrap items-center gap-3 rounded-card border px-[18px] py-4'>
            <span className='text-primary flex shrink-0'>
              <Icons.east size={22} />
            </span>
            <div className='flex min-w-0 flex-1 flex-col gap-1'>
              <div className='text-ink text-sm font-semibold'>How {parentAgent.name} reaches this agent</div>
              <p className='text-ink-3 text-meta leading-normal'>{SUBAGENT_MODE_HELP}</p>
            </div>
            <SubagentModeControl
              mode={edge.mode}
              childName={childAgent.name}
              size='middle'
              onChange={(mode) => setMode(edge, mode)}
            />
          </div>

          <div className='grid grid-cols-1 gap-4 md:grid-cols-3'>
            {permissionCards.map((card) => (
              <div key={card.flag} className='bg-card border-border flex gap-3 rounded-card border px-[18px] py-4'>
                <span className='text-primary flex shrink-0'>{card.icon}</span>
                <div className='flex min-w-0 flex-1 flex-col gap-1'>
                  <div className='text-ink text-sm font-semibold'>{card.title}</div>
                  <p className='text-ink-3 text-meta leading-normal'>{card.body}</p>
                </div>
                <Switch
                  checked={edge[card.flag]}
                  onChange={(v) => toggleFlag(edge, card.flag, v)}
                  aria-label={card.title}
                />
              </div>
            ))}
          </div>

          <PanelCard
            title={
              <span className='inline-flex items-center gap-2 font-semibold'>
                <Icons.rule size={19} className='text-brand' />
                Delegation rules
              </span>
            }
            action={<span className='text-ink-4 text-xs'>Guidance for {parentAgent.name}&apos;s model. Not enforced.</span>}
            bodyClassName='px-5 py-4'
          >
            <ConditionsEditor envId={envId} agentId={agentId} edge={edge} bare />
          </PanelCard>
        </>
      ) : (
        <Alert
          type='warning'
          showIcon
          message="Couldn't find this subagent relationship."
          description='It may have just been removed from the parent agent. Go back to the subagents list to check.'
        />
      )}

      <div className='grid grid-cols-1 gap-4 lg:grid-cols-2'>
        <ToolsPanel
          envId={envId}
          agentId={childAgentId}
          compact
          title={
            <span className='inline-flex items-center gap-2 font-semibold'>
              <Icons.tools size={19} className='text-ink-4' />
              Tools it can use
            </span>
          }
        />
        <SubagentsPanel
          orgId={orgId}
          projectId={projectId}
          envId={envId}
          agentId={childAgentId}
          agentName={childAgent.name}
          title={
            <span className='inline-flex items-center gap-2 font-semibold'>
              <Icons.hierarchy size={19} className='text-ink-4' />
              Its own subagents
            </span>
          }
        />
      </div>

      <AlertModal
        isOpen={confirmRemove}
        onClose={() => setConfirmRemove(false)}
        loading={removeSubagent.isPending}
        title={`Remove ${childAgent.name} from ${parentAgent.name}?`}
        description={`${parentAgent.name} will no longer be able to delegate to or read output from ${childAgent.name}. The agent itself isn't deleted.`}
        confirmLabel='Remove'
        onConfirm={() =>
          removeSubagent.mutate(childAgentId, {
            onSuccess: () => router.push(subagentsListHref),
            onSettled: () => setConfirmRemove(false)
          })
        }
      />
    </div>
  );
}
