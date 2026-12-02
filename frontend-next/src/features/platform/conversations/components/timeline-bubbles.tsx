'use client';

// Transcript bubbles (user / agent replies, avatar, function-source pill) for `timeline-view.tsx`.

import type { ReactNode } from 'react';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import type { MessageTimelineEvent } from '@/types/platform';
import { TranslatedText } from './translated-text';
import { formatClockMs } from '../lib/format';
import { AttachmentChips } from './handoff-ui';

/* ------------------------------------------------------------------------------------------------
 * Bubbles
 * --------------------------------------------------------------------------------------------- */

export function UserBubble({ message }: { message: MessageTimelineEvent }) {
  return (
    <div className='flex max-w-[70%] items-start gap-2.5 self-end'>
      <div className='flex flex-col items-end gap-1'>
        <div className='bg-primary text-primary-foreground rounded-dialog rounded-br-tag px-3.5 py-2.5 text-sm leading-normal whitespace-pre-wrap'>
          <TranslatedText
            messageId={message.messageId}
            content={message.content ?? ''}
            tone='inverse'
          />
        </div>
        <AttachmentChips attachments={message.metadata?.attachments} align='end' />
        {message.metadata?.handoff?.relayed && (
          <span className='text-success-text text-caption'>Sent to the human agent</span>
        )}
        <span className='text-ink-5 font-mono text-caption'>
          {formatClockMs(message.timestamp)}
        </span>
      </div>
      <span className='bg-surface-sunken text-ink-3 flex size-7 shrink-0 items-center justify-center rounded-full'>
        <Icons.user size={15} />
      </span>
    </div>
  );
}

export function AgentBubble({ children, className }: { children: ReactNode; className?: string }) {
  return (
    <div
      className={cn(
        'bg-surface-sunken text-ink max-w-[640px] self-start rounded-dialog rounded-tl-tag px-3.5 py-2.5 text-sm leading-normal whitespace-pre-wrap',
        className
      )}
    >
      {children}
    </div>
  );
}

/** The function that produced an assistant row (`metadata.source === 'function'`), else null. */
function functionSlugOf(message: MessageTimelineEvent): string | null {
  const meta = message.metadata;
  if (meta?.source !== 'function') return null;
  return meta.function?.slug?.trim() || 'function';
}

/** "function: <slug>" next to the agent name of a reply produced by a function, not the model. */
export function FunctionSourcePill({ message }: { message: MessageTimelineEvent }) {
  const slug = functionSlugOf(message);
  if (!slug) return null;
  return (
    <span
      className='bg-surface-sunken text-ink-3 border-border ml-1.5 inline-flex items-center gap-1 rounded-full border px-1.5 py-px align-middle font-mono text-2xs'
      title={
        message.metadata?.function?.runId
          ? `Function run ${message.metadata.function.runId}`
          : undefined
      }
    >
      <Icons.functions size={12} />
      function: {slug}
    </span>
  );
}

export function ReplyText({ reply }: { reply: MessageTimelineEvent }) {
  return <TranslatedText messageId={reply.messageId} content={reply.content ?? ''} />;
}

export function AgentAvatar({ className }: { className?: string }) {
  return (
    <span
      className={cn(
        'bg-brand-soft text-brand flex size-7 shrink-0 items-center justify-center rounded-full',
        className
      )}
    >
      <Icons.xray size={16} />
    </span>
  );
}
