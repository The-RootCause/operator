'use client';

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
import { DIALOG_INPUT, DialogField, MiniSegmented } from '../dialog-field';
import type { ModelConfigEditor } from './use-model-config-editor';

/** 4. API key — required for key-based providers, an optional disclosure otherwise. */
export function ApiKeySection({ editor }: { editor: ModelConfigEditor }) {
  const {
    form,
    provider,
    requiresApiKey,
    optionalKeyOpen,
    setOptionalKeyOpen,
    apiKeyMode,
    setApiKeyMode,
    providerApiKeys,
    providerLabel
  } = editor;

  function renderApiKeyControl() {
    if (apiKeyMode === 'existing') {
      return (
        <form.Field
          name='apiKeyId'
          children={(field) => (
            <Select value={field.state.value} onValueChange={(v) => field.handleChange(v ?? '')}>
              <SelectTrigger
                id='model-api-key'
                className={cn(DIALOG_INPUT, 'w-full')}
                disabled={providerApiKeys.length === 0}
              >
                <span className='flex min-w-0 items-center gap-2'>
                  <Icons.apiKeys size={17} className='text-ink-4 shrink-0' />
                  <SelectValue
                    placeholder={
                      providerApiKeys.length === 0
                        ? `No ${providerLabel} keys saved yet`
                        : `Select a ${providerLabel} key`
                    }
                  />
                </span>
              </SelectTrigger>
              <SelectContent>
                <SelectGroup>
                  {providerApiKeys.map((k) => (
                    <SelectItem key={k.id} value={k.id}>
                      {k.name}
                    </SelectItem>
                  ))}
                </SelectGroup>
              </SelectContent>
            </Select>
          )}
        />
      );
    }
    return (
      <form.Field
        name='plaintextApiKey'
        children={(field) => (
          <div className='relative'>
            <Icons.apiKeys
              size={17}
              className='text-ink-4 pointer-events-none absolute top-1/2 left-3 -translate-y-1/2'
            />
            <Input
              id='model-api-key'
              type='password'
              autoComplete='off'
              placeholder='sk-...'
              value={field.state.value ?? ''}
              onChange={(e) => field.handleChange(e.target.value)}
              onBlur={field.handleBlur}
              className={cn(DIALOG_INPUT, 'text-ink-2 pl-[37px]')}
            />
          </div>
        )}
      />
    );
  }

  function renderApiKeyField(optional: boolean) {
    const hint =
      apiKeyMode === 'new'
        ? `Saved to the organization as "${providerLabel} key", so other models can reuse it.`
        : providerApiKeys.length === 0
          ? `No ${providerLabel} keys yet. Switch to New key to add one.`
          : undefined;
    return (
      <DialogField
        label={optional ? 'API key (optional)' : 'API key'}
        htmlFor='model-api-key'
        hint={
          optional ? (
            <>
              {hint ? `${hint} ` : ''}
              <button
                type='button'
                className='text-primary hover:text-primary-hover'
                onClick={() => setOptionalKeyOpen(false)}
              >
                Don&apos;t use a key
              </button>
            </>
          ) : (
            hint
          )
        }
        aside={
          <MiniSegmented
            value={apiKeyMode}
            onChange={setApiKeyMode}
            options={[
              { value: 'existing', label: 'Saved key' },
              { value: 'new', label: 'New key' }
            ]}
          />
        }
      >
        {renderApiKeyControl()}
      </DialogField>
    );
  }

  return requiresApiKey ? (
    renderApiKeyField(false)
  ) : provider && !optionalKeyOpen ? (
    <button
      type='button'
      onClick={() => setOptionalKeyOpen(true)}
      className='text-primary hover:text-primary-hover flex items-center gap-1 self-start text-body'
    >
      <Icons.add size={16} />
      Add an API key (optional)
    </button>
  ) : optionalKeyOpen ? (
    renderApiKeyField(true)
  ) : null;
}
