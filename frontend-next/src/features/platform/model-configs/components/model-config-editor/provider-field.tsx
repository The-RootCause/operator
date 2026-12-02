'use client';

import { cn } from '@/lib/utils';
import { ProviderTile } from '../model-configs-table';
import { PROVIDER_SHORT_LABEL } from './constants';
import type { ModelConfigEditor } from './use-model-config-editor';

/**
 * 1. Provider — a 3-up tile grid, fed live from GET /providers (never hardcoded — see
 * `model-config-editor-drawer.tsx`'s header comment); comingSoon tiles visible but disabled.
 */
export function ProviderField({ editor }: { editor: ModelConfigEditor }) {
  const { form, providers, setTestResult, setTestedSignature } = editor;
  return (
    <form.Field
      name='provider'
      listeners={{
        onChange: ({ fieldApi }) => {
          // Fields belonging to the *previous* provider stop meaning anything — clear them
          // so a stale base URL/key isn't silently carried over to the new one.
          fieldApi.form.setFieldValue('baseUrl', '');
          fieldApi.form.setFieldValue('apiKeyId', '');
          fieldApi.form.setFieldValue('plaintextApiKey', '');
          setTestResult(null);
          setTestedSignature(null);
        }
      }}
      children={(field) => (
        <div className='flex flex-col gap-1.5'>
          <div className='grid grid-cols-3 gap-2 text-meta' role='radiogroup' aria-label='Provider'>
            {providers.map((p) => {
              const active = field.state.value === p.id;
              const label = PROVIDER_SHORT_LABEL[p.id] ?? p.label;
              return (
                <button
                  key={p.id}
                  type='button'
                  role='radio'
                  aria-checked={active}
                  disabled={p.comingSoon}
                  title={p.label}
                  onClick={() => field.handleChange(p.id)}
                  className={cn(
                    'flex items-center gap-2 rounded-input px-2.5 py-2 text-left transition-colors disabled:cursor-not-allowed disabled:opacity-50',
                    active
                      ? 'border-primary bg-primary-softer text-ink border-[1.5px] font-medium'
                      : 'border-border-strong text-ink hover:bg-hover-wash border'
                  )}
                >
                  <ProviderTile provider={p.id} size={20} />
                  <span className='truncate'>{p.comingSoon ? `${label} (soon)` : label}</span>
                </button>
              );
            })}
          </div>
          {field.state.meta.errors.length > 0 && (
            <div className='text-danger-text text-xs'>Pick a provider.</div>
          )}
        </div>
      )}
    />
  );
}
