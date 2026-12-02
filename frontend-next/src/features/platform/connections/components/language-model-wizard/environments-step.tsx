'use client';

/**
 * Step 4 — "Where should it be available?" (same language as the connections table card).
 * One row per project environment: toggle · env name · whether this connection's key resolves
 * there (and, in manage mode, the saved status of the last test per environment).
 */

import { Icon } from '@/components/icons';
import {
  Card,
  Field,
  StepHeading,
  TextInput,
  Toggle
} from '@/components/platform/connection-wizard/primitives';
import type { ConnectionEnvironment } from '@/features/platform/connections/types';
import { cn } from '@/lib/utils';
import type { Environment } from '@/types/platform';
import Link from 'next/link';

export function EnvironmentsStep({
  orgId,
  projectId,
  name,
  onNameChange,
  environments,
  enabled,
  onToggle,
  secretName,
  keyEnvIds,
  status
}: {
  orgId: string;
  projectId: string;
  name: string;
  onNameChange: (v: string) => void;
  environments: Environment[];
  enabled: Record<string, boolean>;
  onToggle: (envId: string, on: boolean) => void;
  /** `OPENAI_KEY`; null when the provider needs no key. */
  secretName: string | null;
  /** Environments where the secret is (or will be) set. */
  keyEnvIds: string[];
  /** Manage mode: the saved per-environment status. */
  status: ConnectionEnvironment[] | null;
}) {
  return (
    <>
      <StepHeading
        title='Where should it be available?'
        description='Agents in an environment can only pick models from connections that are on there.'
      />
      <div className='flex flex-col gap-[22px]'>
        <Field label='Name' htmlFor='lm-name' help='Shown in model pickers and on Models & data.'>
          <TextInput
            id='lm-name'
            value={name}
            onChange={(e) => onNameChange(e.target.value)}
            placeholder='OpenAI'
          />
        </Field>
        <Card>
          <div className='bg-surface-subtle text-ink-5 text-caption tracking-eyebrow grid grid-cols-[60px_minmax(0,1fr)_minmax(0,1.6fr)] px-0 font-medium uppercase'>
            <div className='px-4 py-2.5'>On</div>
            <div className='px-3 py-2.5'>Environment</div>
            <div className='px-3 py-2.5'>Key</div>
          </div>
          {environments.map((e) => {
            const on = enabled[e.id] ?? false;
            const hasKey = !secretName || keyEnvIds.includes(e.id);
            const saved = status?.find((s) => s.environmentId === e.id);
            return (
              <div
                key={e.id}
                className='border-surface-sunken text-body grid grid-cols-[60px_minmax(0,1fr)_minmax(0,1.6fr)] items-center border-t'
              >
                <div className='py-3 pl-4'>
                  <Toggle
                    checked={on}
                    onChange={(v) => onToggle(e.id, v)}
                    label={`Available in ${e.name}`}
                  />
                </div>
                <div className='flex min-w-0 items-center gap-2 p-3'>
                  <span
                    className={cn(
                      'truncate font-mono text-meta',
                      on ? 'font-medium' : 'text-ink-2'
                    )}
                  >
                    {e.name}
                  </span>
                  {e.isDefault && (
                    <span className='bg-segmented-track text-ink-3 text-caption rounded-tag px-1.5 py-px'>
                      default
                    </span>
                  )}
                </div>
                <div className='flex min-w-0 flex-col gap-0.5 p-3'>
                  {!on ? (
                    <span className='text-ink-6'>Off</span>
                  ) : hasKey ? (
                    <span className='text-success-text flex items-center gap-1.5'>
                      <Icon name='check_circle' size={16} />
                      {secretName ? 'Key set' : 'No key needed'}
                    </span>
                  ) : (
                    <span className='text-danger flex items-start gap-1.5'>
                      <Icon name='error' size={16} className='mt-px shrink-0' />
                      <span>
                        No key — add <span className='font-mono text-xs'>{secretName}</span> to{' '}
                        <Link
                          href={`/orgs/${orgId}/projects/${projectId}/env/${e.id}/variables`}
                          className='text-danger underline underline-offset-2'
                        >
                          {e.name}’s variables
                        </Link>
                      </span>
                    </span>
                  )}
                  {on && saved && saved.problem && (
                    <span className='text-label text-ink-4'>Last saved: {saved.problem}</span>
                  )}
                </div>
              </div>
            );
          })}
          {environments.length === 0 && (
            <div className='text-body text-ink-4 border-surface-sunken border-t p-4'>
              No environments yet.
            </div>
          )}
        </Card>
      </div>
    </>
  );
}
