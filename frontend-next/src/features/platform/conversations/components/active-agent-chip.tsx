'use client';

// Active-agent chip (docs/agent-routing.md): which agent answers this conversation's next turn — the
// root agent, or the specialist a `transfer_to_<slug>` made sticky — with a reset back to the root.
// Shared by the agent chat modal (`features/chat/components/ChatWindow.tsx`) and the conversation
// detail header. Hidden while the query loads; a failed fetch (e.g. an older backend without the
// endpoint) renders nothing rather than an error.

import { useQuery } from '@tanstack/react-query';
import { Tooltip } from 'antd';
import { toast } from 'sonner';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import { getErrorMessage, mutationErrorMessage } from '@/lib/platform-api/errors';
import { activeAgentQueryOptions } from '../api/queries';
import { useResetActiveAgent } from '../api/mutations';
import { agentLabel } from '../lib/routing';

export function ActiveAgentChip({
  conversationId,
  className
}: {
  conversationId: string;
  className?: string;
}) {
  const { data } = useQuery({ ...activeAgentQueryOptions(conversationId), retry: false });
  const reset = useResetActiveAgent(conversationId);
  if (!data) return null;

  const transferred = data.stack.length > 0;
  const top = data.stack.at(-1);
  const active = agentLabel(data.activeAgent);
  const tooltip = transferred
    ? `Transferred from ${agentLabel(top?.from ?? data.rootAgent)}${top?.reason ? ` — ${top.reason}` : ''}. Later turns go to ${active} until it hands back.`
    : `${active} is the conversation's own agent.`;

  return (
    <span
      className={cn(
        'inline-flex max-w-full min-w-0 items-center gap-1.5 rounded-full px-2 py-0.5 text-xs',
        transferred ? 'bg-brand-soft text-brand-text' : 'bg-surface-sunken text-ink-3',
        className
      )}
    >
      <Tooltip title={tooltip}>
        <span className='inline-flex min-w-0 items-center gap-1'>
          <Icons.smartToy size={13} className='shrink-0' />
          <span className='truncate'>
            Active: <span className='font-medium'>{active}</span>
          </span>
        </span>
      </Tooltip>
      {transferred && (
        <Tooltip title={`Back to ${agentLabel(data.rootAgent)} for the next turn`}>
          <button
            type='button'
            aria-label='Reset to the root agent'
            disabled={reset.isPending}
            onClick={() =>
              reset.mutate(undefined, {
                onSuccess: () => toast.success(`Next turn goes to ${agentLabel(data.rootAgent)}`),
                onError: (e) =>
                  toast.error(
                    getErrorMessage(e, mutationErrorMessage(e, "Couldn't reset the active agent."))
                  )
              })
            }
            className='hover:text-ink inline-flex shrink-0 items-center gap-0.5 font-medium disabled:opacity-50'
          >
            <Icons.replay size={13} />
            Reset
          </button>
        </Tooltip>
      )}
    </span>
  );
}
