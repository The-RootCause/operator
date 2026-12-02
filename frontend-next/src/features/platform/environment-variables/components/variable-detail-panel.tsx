'use client';

import * as React from 'react';
import { Button, Input, Select } from 'antd';
import { formatDistanceToNowStrict } from 'date-fns';
import { toast } from 'sonner';
import { Icons } from '@/components/icons';
import { useUpdateEnvironmentVariable } from '../api/mutations';
import { announceChange } from '../lib/announce-change';
import type { Row } from '../lib/matrix';
import {
  VARIABLE_TYPE_OPTIONS,
  variableType,
  type EnvVar,
  type VariableType
} from '../lib/variable-schema';
import { Snippet, Tag } from './variable-badges';

function ago(iso: string | undefined) {
  if (!iso) return null;
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return null;
  return formatDistanceToNowStrict(d)
    .replace(/ seconds?/, 's')
    .replace(/ minutes?/, 'm')
    .replace(/ hours?/, 'h')
    .replace(/ days?/, 'd')
    .replace(/ months?/, 'mo')
    .replace(/ years?/, 'y');
}

/**
 * The design's right-hand detail panel: inline edit of the current environment's value plus the
 * key's declaration (type, secret flag, description — versioned in `variables.yaml`, so in a
 * protected environment a declaration change is proposed as a pull request), where it's
 * referenced, and the row's own timestamps as History. Docked at ≥ lg, a slide-over below.
 */
export function VariableDetailPanel({
  envId,
  row,
  envName,
  onClose,
  onDelete
}: {
  envId: string;
  row: Row;
  envName: string;
  onClose: () => void;
  onDelete: (variable: EnvVar) => void;
}) {
  const ref = `vars.${row.key}`;
  const current = row.current;
  const update = useUpdateEnvironmentVariable(envId, current?.id ?? '');

  const [value, setValue] = React.useState(
    current && !current.isSecret ? (current.value ?? '') : ''
  );
  const [isSecret, setIsSecret] = React.useState(current?.isSecret ?? false);
  const [type, setType] = React.useState<VariableType>(variableType(current));
  const [description, setDescription] = React.useState(current?.description ?? '');

  // A secret's stored value is never returned, so saving one always needs a freshly typed value.
  const needsValue = isSecret || current?.isSecret;
  const typeChanged = !!current && type !== variableType(current);
  const descriptionChanged = !!current && description.trim() !== (current.description ?? '');
  const valueDirty = current
    ? isSecret !== current.isSecret || (needsValue ? value !== '' : value !== (current.value ?? ''))
    : false;
  const dirty = valueDirty || typeChanged || descriptionChanged;
  // Flipping the secret flag needs a freshly typed value; a declaration-only edit of a secret sends
  // `value: null`, which the PUT reads as "keep the stored value".
  const canSave = !!current && dirty && (isSecret === current.isSecret || value !== '');

  async function copyRef() {
    try {
      await navigator.clipboard.writeText(`{{${ref}}}`);
      toast.success('Reference copied');
    } catch {
      toast.error('Could not copy to clipboard');
    }
  }

  function save() {
    if (!current || !canSave) return;
    update.mutate(
      {
        key: current.key,
        // The PUT treats a null value as "keep the stored one" (a secret with no new value typed).
        value: needsValue && value === '' ? null : value,
        isSecret,
        ...(typeChanged ? { type } : {}),
        // An empty string clears the description; `null`/omitted would keep the current one.
        ...(descriptionChanged ? { description: description.trim() } : {})
      },
      {
        onSuccess: (result) => {
          announceChange(result, `Variable "${current.key}" updated`);
          if (isSecret) setValue('');
        },
        onError: () => toast.error("Couldn't save variable. Try again.")
      }
    );
  }

  const created = ago(current?.createdAt ?? undefined);
  const updated =
    current?.updatedAt && current.updatedAt !== current.createdAt ? ago(current.updatedAt) : null;

  return (
    // < lg: a slide-over on the right edge instead of a docked column.
    <aside className='bg-card border-border flex shrink-0 flex-col lg:w-[380px] lg:border-l max-lg:fixed max-lg:inset-y-0 max-lg:right-0 max-lg:z-40 max-lg:w-full max-lg:max-w-[400px] max-lg:overflow-y-auto max-lg:border-l max-lg:shadow-modal'>
      <div className='border-surface-sunken flex flex-col gap-1.5 border-b px-[22px] py-5'>
        <div className='flex items-center gap-2'>
          <div className='text-ink min-w-0 flex-1 truncate font-mono text-title font-semibold'>
            {row.key}
          </div>
          <button
            type='button'
            onClick={copyRef}
            aria-label='Copy reference'
            className='text-ink-4 hover:text-ink'
          >
            <Icons.copy size={19} />
          </button>
          <button
            type='button'
            onClick={onClose}
            aria-label='Close'
            className='text-ink-4 hover:text-ink'
          >
            <Icons.close size={19} />
          </button>
        </div>
        <div className='text-ink-4 flex flex-wrap items-center gap-1.5 text-xs'>
          Reference as
          <span className='bg-brand-soft text-brand-text rounded-tag px-1.5 py-px font-mono'>
            {ref}
          </span>
          {current?.needsValue && <Tag tone='warning'>needs value</Tag>}
        </div>
      </div>

      <div className='border-surface-sunken flex flex-col gap-3.5 border-b px-[22px] py-[18px]'>
        {current ? (
          <>
            <div className='flex flex-col gap-1.5'>
              <label htmlFor='var-panel-value' className='text-ink text-meta font-medium'>
                Value on {envName}
              </label>
              {needsValue ? (
                <Input.Password
                  id='var-panel-value'
                  value={value}
                  onChange={(e) => setValue(e.target.value)}
                  placeholder={
                    current.isSecret && !current.needsValue
                      ? 'Stored · type a new value to replace'
                      : 'Secret value'
                  }
                  autoComplete='new-password'
                  className='h-[38px] rounded-input text-body-lg'
                  onPressEnter={save}
                />
              ) : (
                <Input
                  id='var-panel-value'
                  value={value}
                  onChange={(e) => setValue(e.target.value)}
                  className='h-[38px] rounded-input text-body-lg'
                  onPressEnter={save}
                />
              )}
            </div>
            <div className='grid grid-cols-2 gap-2.5'>
              <div className='flex flex-col gap-1.5'>
                <label htmlFor='var-panel-type' className='text-ink text-meta font-medium'>
                  Type
                </label>
                <Select
                  id='var-panel-type'
                  value={type}
                  onChange={(v) => setType(v)}
                  options={VARIABLE_TYPE_OPTIONS}
                  className='h-9 rounded-input'
                />
              </div>
              <div className='flex flex-col gap-1.5'>
                <label htmlFor='var-panel-visibility' className='text-ink text-meta font-medium'>
                  Visibility
                </label>
                <Select
                  id='var-panel-visibility'
                  value={isSecret ? 'secret' : 'plain'}
                  onChange={(v) => setIsSecret(v === 'secret')}
                  options={[
                    { value: 'plain', label: 'plain' },
                    { value: 'secret', label: 'secret' }
                  ]}
                  className='h-9 rounded-input'
                />
              </div>
            </div>
            <div className='flex flex-col gap-1.5'>
              <label htmlFor='var-panel-description' className='text-ink text-meta font-medium'>
                Description
              </label>
              <Input
                id='var-panel-description'
                value={description}
                onChange={(e) => setDescription(e.target.value)}
                placeholder='What this value is for'
                className='h-9 rounded-input text-body'
                onPressEnter={save}
              />
            </div>
            <div className='flex flex-col gap-1.5'>
              <div className='text-ink text-meta font-medium'>Apply to</div>
              {/* Values are per-environment — this environment is the only honest choice. */}
              <Select
                value='this'
                options={[{ value: 'this', label: `${envName} only` }]}
                className='h-9 rounded-input'
              />
            </div>
            <p className='text-ink-4 text-xs leading-5'>
              Type, secret flag and description are versioned in{' '}
              <span className='font-mono'>variables.yaml</span>; the value stays on {envName}.
            </p>
          </>
        ) : (
          <div className='text-ink-4 text-body'>
            Not set on <span className='font-mono'>{envName}</span>. Switch to an environment that
            has it to edit it there.
          </div>
        )}
      </div>

      <div className='border-surface-sunken flex flex-col gap-2.5 border-b px-[22px] py-4'>
        <div className='ap-eyebrow'>Referenced in</div>
        {row.refs.length === 0 ? (
          <div className='text-ink-4 text-body'>
            No agent instructions or tools on {envName} reference{' '}
            <span className='font-mono'>{ref}</span>.
          </div>
        ) : (
          row.refs.map((r) => (
            <div key={`${r.kind}-${r.id}`} className='flex items-start gap-2.5 text-body'>
              {r.kind === 'agent' ? (
                <Icons.accountTree size={18} className='text-brand shrink-0' />
              ) : (
                <Icons.http size={18} className='text-primary shrink-0' />
              )}
              <div className='flex min-w-0 flex-1 flex-col gap-1'>
                <div className='text-ink truncate font-medium'>
                  {r.name} · {r.where}
                </div>
                {r.snippet && (
                  <div className='bg-surface-sunken text-ink-2 rounded-badge px-2 py-1.5 font-mono text-label leading-normal'>
                    <Snippet text={r.snippet} refKey={row.key} />
                  </div>
                )}
              </div>
            </div>
          ))
        )}
      </div>

      <div className='flex flex-1 flex-col gap-2.5 px-[22px] py-4'>
        <div className='ap-eyebrow'>History</div>
        {created ? (
          <>
            {updated && (
              <div className='flex items-center gap-2.5 text-meta'>
                <Icons.commit size={16} className='text-ink-4 shrink-0 rotate-90' />
                <div className='text-ink flex-1'>Updated</div>
                <div className='text-ink-5 font-mono text-label'>{updated}</div>
              </div>
            )}
            <div className='flex items-center gap-2.5 text-meta'>
              <Icons.commit size={16} className='text-ink-4 shrink-0 rotate-90' />
              <div className='text-ink flex-1'>Created</div>
              <div className='text-ink-5 font-mono text-label'>{created}</div>
            </div>
          </>
        ) : (
          <div className='text-ink-4 text-body'>No history on this environment.</div>
        )}
      </div>

      {current && (
        <div className='border-surface-sunken flex items-center gap-2 border-t px-[22px] py-3.5'>
          <button
            type='button'
            onClick={() => onDelete(current)}
            className='text-danger hover:text-danger-text inline-flex flex-1 items-center gap-1.5 text-body'
          >
            <Icons.trash size={17} />
            Delete
          </button>
          <Button
            type='primary'
            className='rounded-button'
            loading={update.isPending}
            disabled={!canSave}
            onClick={save}
          >
            Save change
          </Button>
        </div>
      )}
    </aside>
  );
}
