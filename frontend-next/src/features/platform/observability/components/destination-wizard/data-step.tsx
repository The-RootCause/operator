'use client';

/**
 * Step 3 — Data: `captureContent` (what is and isn't sent), which environments the destination
 * receives spans from (the router filters on the span's `platform.environment_id`; none ticked =
 * every environment of the project), and a sample of the OpenInference attributes a span carries.
 */

import { Icon } from '@/components/icons';
import {
  Card,
  Checkbox,
  RadioCard,
  SectionEyebrow,
  StepHeading,
  Toggle,
  tdCls,
  thCls
} from '@/components/platform/connection-wizard/primitives';
import { cn } from '@/lib/utils';
import type { Environment } from '@/types/platform';
import type * as React from 'react';
import { sampleAttributes } from './state';

export function DataStep({
  presetLabel,
  captureContent,
  onCaptureContent,
  environments,
  environmentIds,
  onEnvironmentIds
}: {
  presetLabel: string;
  captureContent: boolean;
  onCaptureContent: (v: boolean) => void;
  environments: Environment[];
  /** [] = every environment. */
  environmentIds: string[];
  onEnvironmentIds: (ids: string[]) => void;
}) {
  const all = environmentIds.length === 0;
  const attrs = sampleAttributes(captureContent);
  return (
    <>
      <StepHeading title='What gets sent' description={`Every agent turn becomes a trace: one span per LLM call, tool run, retrieval and handoff.`} />
      <div className='flex max-w-[720px] flex-col gap-6'>
        <Card className='flex flex-col gap-3 px-4 py-4'>
          <div className='flex items-start gap-3'>
            <div className='flex min-w-0 flex-1 flex-col gap-1'>
              <div className='text-body-lg font-medium'>Capture content</div>
              <div className='text-meta text-ink-3 leading-normal'>
                Include prompts, model replies, tool inputs and outputs, and retrieved passages. Useful for debugging and
                evals in {presetLabel}, but it means conversation text leaves this platform.
              </div>
            </div>
            <Toggle checked={captureContent} onChange={onCaptureContent} label='Capture content' />
          </div>
          <div className='grid grid-cols-1 gap-3 @xl:grid-cols-3'>
            <Bullet icon='check_circle' tone='success' title='Always sent'>
              Span names and timings, model and provider, token counts, agent and tool names, session and environment ids.
            </Bullet>
            <Bullet icon={captureContent ? 'check_circle' : 'block'} tone={captureContent ? 'success' : 'muted'} title={captureContent ? 'Sent (content on)' : 'Not sent (content off)'}>
              Message text, tool arguments and results, retrieved documents, state values.
            </Bullet>
            <Bullet icon='verified_user' tone='muted' title='Never sent'>
              Environment secrets (redacted from every value), API keys and these destination headers.
            </Bullet>
          </div>
        </Card>

        <div className='flex flex-col gap-2.5'>
          <SectionEyebrow>Environments</SectionEyebrow>
          <div className='grid grid-cols-1 gap-2.5 @xl:grid-cols-2'>
            <RadioCard
              mono={false}
              checked={all}
              onSelect={() => onEnvironmentIds([])}
              title='Every environment'
              description='Including environments created later.'
            />
            <RadioCard
              mono={false}
              checked={!all}
              disabled={environments.length === 0}
              onSelect={() => onEnvironmentIds(environments.slice(0, 1).map((e) => e.id))}
              title='Only some'
              description='E.g. production only. Spans from the others aren’t exported here.'
            />
          </div>
          {!all && (
            <Card>
              {environments.map((e, i) => {
                const checked = environmentIds.includes(e.id);
                return (
                  <label
                    key={e.id}
                    className={cn('text-body flex cursor-pointer items-center gap-3 px-4 py-3', i > 0 && 'border-surface-sunken border-t')}
                  >
                    <Checkbox
                      checked={checked}
                      label={e.name}
                      onChange={(v) => {
                        const next = v ? [...environmentIds, e.id] : environmentIds.filter((id) => id !== e.id);
                        // Unticking the last one would mean "every environment": keep one.
                        onEnvironmentIds(next.length ? next : environmentIds);
                      }}
                    />
                    <span className='font-mono text-xs'>{e.name}</span>
                    {e.isDefault && <span className='text-ink-4 text-xs'>default</span>}
                  </label>
                );
              })}
            </Card>
          )}
        </div>

        <div className='flex flex-col gap-2.5'>
          <SectionEyebrow>Sample span attributes (OpenInference)</SectionEyebrow>
          <Card>
            <table className='w-full table-fixed border-collapse'>
              <thead>
                <tr>
                  <th className={cn(thCls, 'w-[55%]')}>Attribute</th>
                  <th className={thCls}>Example</th>
                  <th className={cn(thCls, 'w-[88px]')}>Sent</th>
                </tr>
              </thead>
              <tbody>
                {attrs.map((a) => (
                  <tr key={a.key} className={cn(!a.sent && 'text-ink-5')}>
                    <td className={cn(tdCls, 'truncate font-mono text-xs', !a.sent && 'line-through')} title={a.key}>
                      {a.key}
                    </td>
                    <td className={cn(tdCls, 'text-ink-3 truncate text-xs')}>{a.example}</td>
                    <td className={cn(tdCls, 'text-xs')}>
                      {a.sent ? <span className='text-success-text'>Yes</span> : <span>No</span>}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </Card>
        </div>
      </div>
    </>
  );
}

function Bullet({
  icon,
  tone,
  title,
  children
}: {
  icon: 'check_circle' | 'block' | 'verified_user';
  tone: 'success' | 'muted';
  title: string;
  children: React.ReactNode;
}) {
  return (
    <div className='bg-surface-subtle flex flex-col gap-1 rounded-tile px-3 py-2.5'>
      <div className={cn('text-meta flex items-center gap-1.5 font-medium', tone === 'success' ? 'text-success-text' : 'text-ink-2')}>
        <Icon name={icon} size={16} className='shrink-0' />
        {title}
      </div>
      <div className='text-xs text-ink-3 leading-normal'>{children}</div>
    </div>
  );
}
