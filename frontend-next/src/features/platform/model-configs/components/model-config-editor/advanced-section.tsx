'use client';

import { Alert } from 'antd';
import { Icons } from '@/components/icons';
import { Input } from '@/components/ui/input';
import {
  Select,
  SelectContent,
  SelectGroup,
  SelectItem,
  SelectTrigger,
  SelectValue
} from '@/components/ui/select';
import { cn } from '@/lib/utils';
import { DIALOG_INPUT, DialogField } from '../dialog-field';
import { NO_FALLBACK, type NumberFieldName } from './constants';
import type { ModelConfigEditor } from './use-model-config-editor';

/**
 * 5. Advanced — one summary row, expands in place. Forced open by the hook's effect
 * when editing a config that already has a fallback, or after a fallback-related save error.
 */
export function AdvancedSection({ editor }: { editor: ModelConfigEditor }) {
  const {
    form,
    advancedOpen,
    setAdvancedOpen,
    advancedSummary,
    fallbackCandidates,
    selectedFallback,
    candidateLabel,
    createsObviousCycle,
    saveError,
    setSaveError
  } = editor;

  function renderNumberField(
    name: NumberFieldName,
    label: string,
    range: { step: number; min?: number; max?: number }
  ) {
    return (
      <form.Field
        name={name}
        children={(field) => (
          <DialogField label={label} htmlFor={`model-${name}`} errors={field.state.meta.errors}>
            <Input
              id={`model-${name}`}
              type='number'
              {...range}
              value={field.state.value ?? ''}
              // Clearing writes `undefined` (same as `field.TextField`) so Zod reports its human message.
              onChange={(e) =>
                field.handleChange(
                  (e.target.value === '' ? undefined : Number(e.target.value)) as number
                )
              }
              onBlur={field.handleBlur}
              className={DIALOG_INPUT}
            />
          </DialogField>
        )}
      />
    );
  }

  return (
    <div className='border-border overflow-hidden rounded-input border'>
      <button
        type='button'
        aria-expanded={advancedOpen}
        onClick={() => setAdvancedOpen((v) => !v)}
        className='hover:bg-hover-wash flex w-full items-center gap-2 px-3 py-2.5 text-left text-body'
      >
        <Icons.adjustments size={18} className='text-ink-4 shrink-0' />
        <span className='text-ink flex-1'>Advanced</span>
        <span className='text-ink-4 truncate text-xs'>{advancedSummary}</span>
        {advancedOpen ? (
          <Icons.chevronUp size={18} className='text-ink-4 shrink-0' />
        ) : (
          <Icons.chevronDown size={18} className='text-ink-4 shrink-0' />
        )}
      </button>
      {advancedOpen && (
        <div className='border-surface-sunken flex flex-col gap-3.5 border-t px-3 py-3.5'>
          <div className='grid grid-cols-2 gap-3'>
            {renderNumberField('temperature', 'Temperature', { step: 0.1, min: 0, max: 2 })}
            {renderNumberField('maxTokens', 'Max tokens', { step: 1, min: 1 })}
          </div>
          {/* Fallback model chain — if this config's primary LLM call fails after
              `maxRetries` attempts (exponential backoff between them), the conversation
              automatically falls back to the picked config, which can itself have its own
              fallback, forming a chain. */}
          <form.Field
            name='fallbackModelConfigId'
            children={(field) => (
              <DialogField
                label='Fallback model'
                htmlFor='model-fallback'
                hint={
                  fallbackCandidates.length === 0
                    ? 'Add another model in this project to enable a fallback.'
                    : 'If every retry fails, the conversation continues on this model instead.'
                }
              >
                <Select
                  value={field.state.value}
                  onValueChange={(v) => field.handleChange(v ?? NO_FALLBACK)}
                >
                  <SelectTrigger id='model-fallback' className={cn(DIALOG_INPUT, 'w-full')}>
                    <SelectValue placeholder='No fallback' />
                  </SelectTrigger>
                  <SelectContent>
                    <SelectGroup>
                      <SelectItem value={NO_FALLBACK}>No fallback</SelectItem>
                      {fallbackCandidates.map((c) => (
                        <SelectItem key={c.id} value={c.id}>
                          {candidateLabel(c)}
                        </SelectItem>
                      ))}
                    </SelectGroup>
                  </SelectContent>
                </Select>
              </DialogField>
            )}
          />
          {createsObviousCycle && (
            <Alert
              type='warning'
              showIcon
              message={`This would create a fallback loop: "${selectedFallback ? candidateLabel(selectedFallback) : ''}" already falls back to this model.`}
            />
          )}
          {saveError && (
            <Alert
              type='error'
              showIcon
              closable
              message="Couldn't save"
              description={saveError}
              onClose={() => setSaveError(null)}
            />
          )}
          <div className='grid grid-cols-3 gap-3'>
            {renderNumberField('maxRetries', 'Retries', { step: 1, min: 1, max: 20 })}
            {renderNumberField('retryInitialDelayMs', 'First delay (ms)', {
              step: 100,
              min: 0,
              max: 60_000
            })}
            {renderNumberField('retryBackoffMultiplier', 'Backoff ×', {
              step: 0.5,
              min: 1,
              max: 10
            })}
          </div>
        </div>
      )}
    </div>
  );
}
