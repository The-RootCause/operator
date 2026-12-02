'use client';

import { Icons } from '@/components/icons';
import { Pill, type PillTone } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import type { ChatMessage, ConnectionStatus, DebugLogEntry } from './chat-window-types';

/** Inline step row between bubbles — a tool call or a hand-off, as already logged from the SSE stream. */
export function ActivityLine({ entry }: { entry: DebugLogEntry }) {
  const isTool = entry.category === 'TOOL_CALL';
  // The hop-cap marker is neutral, not a brand-tinted hand-off.
  const isHopCap = (entry.payload as { type?: unknown } | undefined)?.type === 'hop_cap_reached';
  const isRouting = entry.category === 'ROUTING' && !isHopCap;
  return (
    <div className='flex items-center gap-2 pl-[38px]'>
      <span
        className={cn(
          'border-border inline-flex max-w-full items-center gap-2 rounded-lg border px-2.5 py-1 text-meta',
          isRouting ? 'bg-brand-soft text-brand-text border-brand-border' : 'bg-surface-subtle text-ink-2'
        )}
      >
        {isHopCap ? (
          <Icons.info size={14} className='text-ink-4 shrink-0' />
        ) : isTool ? (
          <Icons.tools size={14} className='text-primary shrink-0' />
        ) : isRouting ? (
          <Icons.east size={14} className='text-brand shrink-0' />
        ) : (
          <Icons.split size={14} className='text-primary shrink-0' />
        )}
        <span className='truncate font-mono'>{entry.summary}</span>
      </span>
    </div>
  );
}

export function ChatBubble({
  message,
  sender = message?.role ?? 'assistant',
  content = message?.content ?? '',
  agentName = message?.agentName ?? null,
  streaming
}: {
  message?: ChatMessage;
  sender?: ChatMessage['role'];
  content?: string;
  /** Assistant bubbles: the agent that answered this hop (agent routing). */
  agentName?: string | null;
  streaming?: boolean;
}) {
  if (sender === 'notice') {
    return (
      <div className='text-ink-3 flex items-center justify-center gap-1.5 self-center text-xs'>
        <Icons.supportAgent size={14} />
        <span className='italic'>{content}</span>
      </div>
    );
  }
  if (sender === 'human_agent') {
    return (
      <div className='flex max-w-[85%] items-start gap-2.5'>
        <span className='bg-success-soft text-success-text flex size-7 shrink-0 items-center justify-center rounded-full text-xs font-semibold'>
          {message?.agentName ? message.agentName.slice(0, 1).toUpperCase() : <Icons.supportAgent size={15} />}
        </span>
        <div className='flex min-w-0 flex-col gap-1'>
          <span className='text-ink-3 text-xs'>
            <span className='text-ink font-medium'>{message?.agentName ?? 'Human agent'}</span> · human
          </span>
          {message?.imageUrl ? (
            <a href={message.imageUrl} target='_blank' rel='noreferrer noopener'>
              {/* eslint-disable-next-line @next/next/no-img-element -- attachment from the handoff service */}
              <img src={message.imageUrl} alt={content || 'image'} className='max-h-48 rounded-input object-cover' />
            </a>
          ) : (
            <div className='bg-success-soft text-ink border-success-border rounded-2xl rounded-tl-xs border px-3.5 py-2.5 text-sm leading-normal whitespace-pre-wrap'>
              {message?.fileUrl ? (
                <a href={message.fileUrl} target='_blank' rel='noreferrer noopener' className='text-primary hover:text-primary-hover underline'>
                  {content || 'File'}
                </a>
              ) : (
                content
              )}
            </div>
          )}
        </div>
      </div>
    );
  }
  if (sender === 'user') {
    return (
      <div className='flex max-w-[80%] items-start gap-2.5 self-end'>
        <div className='bg-primary text-primary-foreground rounded-2xl rounded-br-xs px-3.5 py-2.5 text-sm leading-normal whitespace-pre-wrap'>
          {content}
        </div>
        <span className='bg-surface-sunken text-ink-3 flex size-7 shrink-0 items-center justify-center rounded-full'>
          <Icons.user size={15} />
        </span>
      </div>
    );
  }
  return (
    <div className='flex max-w-[85%] items-start gap-2.5'>
      <span className='bg-brand-soft text-brand flex size-7 shrink-0 items-center justify-center rounded-full'>
        <Icons.xray size={16} />
      </span>
      <div className='flex min-w-0 flex-col gap-1'>
        {(agentName || message?.functionSlug) && (
          <span className='text-ink-3 flex flex-wrap items-center gap-1.5 text-xs font-medium'>
            {agentName}
            {message?.functionSlug && <FunctionPill slug={message.functionSlug} />}
          </span>
        )}
        <div className='bg-surface-sunken text-ink rounded-2xl rounded-tl-xs px-3.5 py-2.5 text-sm leading-normal whitespace-pre-wrap'>
          {content}
          {streaming && <span className='ml-0.5 inline-block h-3.5 w-1.5 animate-pulse bg-current align-middle' />}
        </div>
      </div>
    </div>
  );
}

/** "function: <slug>" — an assistant message produced by a function, not the model. */
function FunctionPill({ slug }: { slug: string }) {
  return (
    <span className='bg-surface-sunken text-ink-3 border-border inline-flex items-center gap-1 rounded-full border px-1.5 py-px font-mono text-2xs font-normal'>
      <Icons.functions size={12} />
      function: {slug}
    </span>
  );
}

export function ConnectionBadge({ status }: { status: ConnectionStatus }) {
  const map: Record<ConnectionStatus, { label: string; tone: PillTone }> = {
    idle: { label: 'Idle', tone: 'neutral' },
    closed: { label: 'Idle', tone: 'neutral' },
    connecting: { label: 'Connecting…', tone: 'primary' },
    open: { label: 'Streaming', tone: 'primary' },
    error: { label: 'Error', tone: 'danger' }
  };
  const { label, tone } = map[status];
  return (
    <Pill
      tone={tone}
      icon={
        status === 'open' || status === 'connecting' ? (
          <span className='conversation-state-dot conversation-state-dot--live' style={{ color: 'currentColor' }} />
        ) : undefined
      }
    >
      {label}
    </Pill>
  );
}
