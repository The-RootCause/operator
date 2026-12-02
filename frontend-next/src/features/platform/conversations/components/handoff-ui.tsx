'use client';

// Human-handoff pieces of the transcript (see backend `HumanHandoffService`): a human agent's
// message (role `human_agent`, `metadata.humanAgent = {id, name, avatarUrl}`), the handoff
// service's notices (role `handoff`), attachment chips (`metadata.attachments`, images get a
// thumbnail), and the `handoff` timeline markers (requested / started / ended / failed /
// relay_failed; `relayed` is noise and not drawn).

import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import type { MessageAttachment, MessageTimelineEvent } from '@/types/platform';
import { formatClockMs } from '../lib/format';
import type { HandoffTimelineEvent } from '../lib/turns';
import { FileTypeIcon } from '@/components/icons/type-icons';

export function isHumanAgentMessage(m: MessageTimelineEvent) {
  return m.role === 'human_agent';
}

export function isHandoffNotice(m: MessageTimelineEvent) {
  return m.role === 'handoff';
}

export function AttachmentChips({ attachments, align = 'start' }: { attachments?: MessageAttachment[] | null; align?: 'start' | 'end' }) {
  if (!attachments?.length) return null;
  return (
    <div className={cn('flex flex-wrap gap-2', align === 'end' ? 'justify-end' : 'justify-start')}>
      {attachments.map((a, i) => {
        const image = a.mimeType?.toLowerCase().startsWith('image/');
        return (
          <a
            key={`${a.url}-${i}`}
            href={a.url}
            target='_blank'
            rel='noreferrer noopener'
            className='border-border bg-card hover:border-border-strong text-ink flex max-w-[240px] items-center gap-2 rounded-input border p-1.5 pr-2.5 text-meta'
            title={a.filename ?? a.url}
          >
            {image ? (
              // eslint-disable-next-line @next/next/no-img-element -- external, arbitrary-host attachment URL
              <img src={a.url} alt={a.filename ?? 'image'} className='size-10 shrink-0 rounded-tag object-cover' />
            ) : (
              <span className='bg-surface-sunken text-ink-3 flex size-10 shrink-0 items-center justify-center rounded-tag'>
                <FileTypeIcon name={a.filename ?? a.url} mime={a.mimeType} size={20} />
              </span>
            )}
            <span className='flex min-w-0 flex-col'>
              <span className='truncate font-medium'>{a.filename ?? 'Attachment'}</span>
              <span className='text-ink-4 truncate text-caption'>
                {[a.mimeType, a.size != null ? formatBytes(a.size) : null].filter(Boolean).join(' · ') || 'file'}
              </span>
            </span>
          </a>
        );
      })}
    </div>
  );
}

function formatBytes(n: number) {
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / 1024 / 1024).toFixed(1)} MB`;
}

export function HumanAgentAvatar({ name, avatarUrl }: { name?: string | null; avatarUrl?: string | null }) {
  if (avatarUrl) {
    // eslint-disable-next-line @next/next/no-img-element -- avatar from the customer's handoff service
    return <img src={avatarUrl} alt={name ?? 'Human agent'} className='size-7 shrink-0 rounded-full object-cover' />;
  }
  return (
    <span className='bg-success-soft text-success-text flex size-7 shrink-0 items-center justify-center rounded-full text-xs font-semibold'>
      {name ? name.slice(0, 1).toUpperCase() : <Icons.supportAgent size={15} />}
    </span>
  );
}

/** A human agent's message: distinct (success-tinted) bubble, the agent's name and avatar. */
export function HumanAgentMessage({ message }: { message: MessageTimelineEvent }) {
  const agent = message.metadata?.humanAgent;
  return (
    <div className='flex max-w-[70%] items-start gap-2.5 self-start'>
      <HumanAgentAvatar name={agent?.name} avatarUrl={agent?.avatarUrl} />
      <div className='flex min-w-0 flex-col gap-1'>
        <span className='text-ink-3 flex items-center gap-1.5 text-xs'>
          <span className='text-ink font-medium'>{agent?.name ?? 'Human agent'}</span>
          <span className='bg-success-soft text-success-text rounded-full px-1.5 py-px text-caption'>Human</span>
        </span>
        <div className='bg-success-soft text-ink border-success-border rounded-dialog rounded-tl-tag border px-3.5 py-2.5 text-sm leading-normal whitespace-pre-wrap'>
          {message.content ?? ''}
        </div>
        <AttachmentChips attachments={message.metadata?.attachments} />
        <span className='text-ink-5 font-mono text-caption'>{formatClockMs(message.timestamp)}</span>
      </div>
    </div>
  );
}

/** A notice from the handoff service ("Connecting you to Sam…", "Sam left the chat"). */
export function HandoffNotice({ message }: { message: MessageTimelineEvent }) {
  return (
    <div className='text-ink-3 flex items-center justify-center gap-1.5 self-center text-xs'>
      <Icons.supportAgent size={14} />
      <span className='italic'>{message.content}</span>
    </div>
  );
}

const MARKER_LABEL: Record<string, string> = {
  requested: 'Handoff to a human requested',
  started: 'Human agent joined',
  ended: 'Handoff ended — AI resumed',
  failed: 'Handoff failed',
  relay_failed: 'Message not delivered to the human agent'
};

export function HandoffMarker({ event }: { event: HandoffTimelineEvent }) {
  const label = MARKER_LABEL[event.kind];
  if (!label) return null;
  const danger = event.kind === 'failed' || event.kind === 'relay_failed';
  const agentName = (event.detail?.agent as { name?: string } | undefined)?.name;
  const error = typeof event.detail?.error === 'string' ? event.detail.error : null;
  const reason = typeof event.detail?.reason === 'string' && event.kind === 'ended' ? event.detail.reason : null;
  return (
    <div className='flex items-center gap-3' role='separator'>
      <span className={cn('h-px flex-1', danger ? 'bg-danger-border' : 'bg-success-border')} />
      <span
        className={cn(
          'flex max-w-[80%] items-center gap-1.5 rounded-full px-2.5 py-1 text-xs',
          danger ? 'bg-danger-soft text-danger-text' : 'bg-success-soft text-success-text'
        )}
        title={error ?? undefined}
      >
        {danger ? <Icons.alertCircle size={14} /> : <Icons.supportAgent size={14} />}
        <span className='truncate'>
          {label}
          {event.kind === 'started' && agentName ? ` · ${agentName}` : ''}
          {reason ? ` · ${reason.replaceAll('_', ' ')}` : ''}
          {error ? ` · ${error}` : ''}
        </span>
        <span className='font-mono opacity-70'>{formatClockMs(event.timestamp)}</span>
      </span>
      <span className={cn('h-px flex-1', danger ? 'bg-danger-border' : 'bg-success-border')} />
    </div>
  );
}
