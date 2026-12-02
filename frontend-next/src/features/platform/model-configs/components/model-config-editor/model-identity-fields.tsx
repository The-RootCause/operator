'use client';

import { Icons } from '@/components/icons';
import { Input } from '@/components/ui/input';
import { cn } from '@/lib/utils';
import { DIALOG_INPUT, DialogField } from '../dialog-field';
import type { ModelConfigEditor } from './use-model-config-editor';

/** 2. Model name, 2b. slug and 3. base URL (only for providers that support one). */
export function ModelIdentityFields({ editor }: { editor: ModelConfigEditor }) {
  const { form, provider, providerEntry, isCreate, supportsCustomBaseUrl } = editor;
  return (
    <>
      {/* 2. Model — free text (any id the provider supports) with the catalog's examples as a
          native suggestion list, styled as the design's 40px dropdown. */}
      <form.Field
        name='modelName'
        children={(field) => (
          <DialogField
            label='Model'
            htmlFor='model-name'
            errors={field.state.meta.isTouched ? field.state.meta.errors : []}
          >
            <div className='relative'>
              <Input
                id='model-name'
                list='model-name-examples'
                disabled={!provider}
                placeholder={providerEntry?.exampleModelNames[0] ?? 'e.g. gpt-4o'}
                value={field.state.value}
                onChange={(e) => field.handleChange(e.target.value)}
                onBlur={field.handleBlur}
                className={cn(DIALOG_INPUT, 'pr-9')}
              />
              <Icons.chevronDown
                size={18}
                className='text-ink-4 pointer-events-none absolute top-1/2 right-3 -translate-y-1/2'
              />
              <datalist id='model-name-examples'>
                {(providerEntry?.exampleModelNames ?? []).map((m) => (
                  <option key={m} value={m}>
                    {m}
                  </option>
                ))}
              </datalist>
            </div>
          </DialogField>
        )}
      />

      {/* 2b. Slug — the portable name agent.yaml / kb.yaml / function steps use in git. */}
      <form.Field
        name='slug'
        children={(field) => (
          <DialogField
            label='Slug (optional)'
            htmlFor='model-slug'
            errors={field.state.meta.isTouched ? field.state.meta.errors : []}
          >
            <Input
              id='model-slug'
              value={field.state.value ?? ''}
              onChange={(e) => field.handleChange(e.target.value)}
              onBlur={field.handleBlur}
              placeholder={isCreate ? 'Derived from the model name' : undefined}
              className={cn(DIALOG_INPUT, 'font-mono text-body md:text-body')}
            />
            <p className='text-ink-4 mt-1 text-xs'>
              {isCreate
                ? 'How agents, knowledge bases and functions name this model in the repository.'
                : 'Renaming it breaks definitions in the repository that still use the old slug.'}
            </p>
          </DialogField>
        )}
      />

      {/* 3. Base URL — only for providers that support one. */}
      {supportsCustomBaseUrl && (
        <form.Field
          name='baseUrl'
          children={(field) => (
            <DialogField
              label={`Base URL${provider === 'OPENAI_COMPATIBLE' ? '' : ' (optional)'}`}
              htmlFor='model-base-url'
            >
              <Input
                id='model-base-url'
                value={field.state.value ?? ''}
                onChange={(e) => field.handleChange(e.target.value)}
                onBlur={field.handleBlur}
                placeholder={
                  provider === 'OLLAMA'
                    ? 'http://localhost:11434/v1'
                    : provider === 'AZURE_OPENAI'
                      ? 'https://your-resource.openai.azure.com'
                      : 'https://your-gateway.example.com/v1'
                }
                className={cn(DIALOG_INPUT, 'font-mono text-body md:text-body')}
              />
            </DialogField>
          )}
        />
      )}
    </>
  );
}
