'use client';

import { Tooltip } from 'antd';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import { ActiveAgentChip } from '@/features/platform/conversations/components/active-agent-chip';
import type { ConnectionStatus } from './chat-window-types';
import { ConnectionBadge } from './ChatBubbles';

/** The chat's title bar: connection status, the active agent, the handoff chip and the Events button. */
export function ChatWindowHeader({
  status,
  conversationStarted,
  conversationId,
  handoffActive,
  onReturnToAi,
  debugOpen,
  onOpenDebug,
  debugEventCount
}: {
  status: ConnectionStatus;
  conversationStarted: boolean;
  conversationId: string | null;
  handoffActive: boolean;
  onReturnToAi: () => void;
  debugOpen: boolean;
  onOpenDebug: () => void;
  debugEventCount: number;
}) {
  return (
    <div className='border-border flex items-center justify-between gap-3 border-b px-5 py-3'>
      <div className='flex min-w-0 flex-wrap items-center gap-2.5'>
        <span className='bg-brand-soft text-brand flex size-7 items-center justify-center rounded-full'>
          <Icons.xray size={16} />
        </span>
        <span className='text-ink text-sm font-medium'>Test conversation</span>
        <ConnectionBadge status={status} />
        {conversationStarted && conversationId && <ActiveAgentChip conversationId={conversationId} />}
        {handoffActive && (
          <span className='bg-success-soft text-success-text inline-flex items-center gap-1.5 rounded-full px-2 py-0.5 text-xs'>
            <Icons.supportAgent size={13} />
            Human agent
            <button type='button' onClick={onReturnToAi} className='text-primary hover:text-primary-hover ml-1 font-medium'>
              Return to AI
            </button>
          </span>
        )}
      </div>
      <Tooltip title='Debug events'>
        <button
          type='button'
          onClick={onOpenDebug}
          className={cn(
            'text-ink-3 hover:text-ink border-border inline-flex h-8 items-center gap-1.5 rounded-md border px-2.5 text-meta font-medium transition-colors',
            debugOpen && 'bg-surface-sunken'
          )}
        >
          <Icons.code size={15} />
          Events
          <span className='bg-surface-sunken text-ink-3 rounded-full px-1.5 font-mono text-caption'>{debugEventCount}</span>
        </button>
      </Tooltip>
    </div>
  );
}
