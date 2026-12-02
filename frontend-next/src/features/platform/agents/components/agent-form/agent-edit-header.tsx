'use client';

import Link from 'next/link';
import { Tooltip } from 'antd';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import { SyncStatusPill } from '../list-primitives';
import type { Agent } from '@/types/platform';
import type { AgentFormController } from './use-agent-form';

/** Agent editor header: name + main/subagent pill + sync status, file path, and the actions. */
export function AgentEditHeader({ ctx, agent }: { ctx: AgentFormController; agent: Agent }) {
  const {
    orgId,
    projectId,
    envId,
    agentId,
    base,
    isMainAgent,
    isSubagent,
    parentAgentId,
    parentAgent,
    envLoaded,
    setChatOpen,
    setRemoveDialogOpen
  } = ctx;
  const headerButton =
    'border-border-strong bg-card text-ink hover:text-ink hover:border-ink-6 inline-flex h-[34px] shrink-0 items-center gap-1.5 rounded-button border px-3.5 text-body font-medium whitespace-nowrap transition-colors';

  return (
    <div className='flex flex-wrap items-end justify-between gap-4'>
      <div className='flex min-w-0 flex-col gap-2'>
        <div className='flex items-center gap-3'>
          <h2 className='text-ink truncate text-display leading-none font-semibold tracking-snug'>
            {agent.name}
          </h2>
          {isMainAgent && (
            <span className='bg-brand-soft text-brand rounded-full px-2 py-0.5 text-xs'>
              Main agent
            </span>
          )}
          {isSubagent && (
            <Link
              href={`${base}/${parentAgentId}`}
              className='bg-surface-sunken text-ink-2 hover:text-ink inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-xs'
            >
              <Icons.cornerDownRight size={12} />
              Subagent of {parentAgent?.name ?? 'parent agent'}
            </Link>
          )}
          {agent.syncStatus !== 'CLEAN' && <SyncStatusPill status={agent.syncStatus} />}
        </div>
        <div className='text-ink-3 flex min-w-0 items-center gap-2.5 text-body'>
          <span className='font-mono text-xs'>{agent.filePath || agent.slug}</span>·
          <span className='truncate'>
            {!envLoaded
              ? agent.description
              : agent.description ||
                (isMainAgent
                  ? 'Entry point for every conversation on this branch.'
                  : 'No description.')}
          </span>
        </div>
      </div>
      <div className='flex shrink-0 items-center gap-2'>
        <Link
          href={`/orgs/${orgId}/projects/${projectId}/env/${envId}/conversations?agentId=${agentId}`}
          className={headerButton}
        >
          <Icons.history size={17} />
          Conversations
        </Link>
        {isSubagent ? (
          <Tooltip
            title={`Subagents aren't chatted with directly — chat with ${parentAgent?.name ?? 'the parent agent'} instead, which can delegate to this one.`}
          >
            <Link href={`${base}/${parentAgentId}`} className={headerButton}>
              <Icons.chat size={17} />
              Chat with {parentAgent?.name ?? 'parent'}
            </Link>
          </Tooltip>
        ) : (
          <button type='button' className={headerButton} onClick={() => setChatOpen(true)}>
            <Icons.chat size={17} />
            Test in chat
          </button>
        )}
        {/* Hidden entirely (not just disabled) for the main agent — the backend 400s on deleting
            it (see `service.ts`'s `deleteAgent`). Every other agent can be removed from here. */}
        {envLoaded && !isMainAgent && (
          <Tooltip title='Delete agent'>
            <button
              type='button'
              className={cn(
                headerButton,
                'text-danger-text hover:text-danger-text hover:border-danger-border px-2.5'
              )}
              onClick={() => setRemoveDialogOpen(true)}
              aria-label='Delete agent'
            >
              <Icons.trash size={17} />
            </button>
          </Tooltip>
        )}
      </div>
    </div>
  );
}
