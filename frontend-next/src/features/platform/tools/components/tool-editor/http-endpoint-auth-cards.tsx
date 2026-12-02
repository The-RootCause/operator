'use client';

import { Icons } from '@/components/icons';
import { Select } from 'antd';
import { cn } from '@/lib/utils';
import type { VariableSuggestion } from '@/components/forms/fields/variable-autocomplete/variable-autocomplete';
import { HTTP_METHOD_OPTIONS, type ToolFormValues } from '../../schemas/tool';
import { AUTH_SCHEMES, ChipOverlay, withAuth, type detectAuth } from '../request-tab-parts';
import { VariableAutocompleteInlineInput, VariableAutocompleteTextField } from './lazy-fields';
import type { ToolEditorForm } from './use-tool-editor-form';

/** Request tab (HTTP): method + URL with `{{`-autocomplete. */
export function HttpEndpointCard({
  form,
  variableSuggestions
}: {
  form: ToolEditorForm;
  variableSuggestions: VariableSuggestion[];
}) {
  return (
    <section className='bg-card border-border flex flex-col gap-3 rounded-card border px-5 py-[18px]'>
      <h3 className='text-ink text-sm font-semibold'>Endpoint</h3>
      <div className='flex items-center gap-2'>
        <form.Field
          name='httpMethod'
          children={(field) => (
            <Select
              value={field.state.value}
              onChange={(v) => field.handleChange(v)}
              options={HTTP_METHOD_OPTIONS}
              popupMatchSelectWidth={false}
              suffixIcon={<Icons.chevronDown size={16} className='text-ink-4' />}
              className={cn(
                'h-10 w-[74px] shrink-0 font-mono font-semibold [&.ant-select]:rounded-input',
                field.state.value === 'GET' && '[&_.ant-select-selection-item]:text-success'
              )}
            />
          )}
        />
        <form.Field
          name='httpUrl'
          children={(field) => (
            <ChipOverlay
              value={field.state.value}
              className='flex-1 [&_input]:border-border-strong [&_input]:h-10 [&_input]:rounded-input [&_input]:px-3 [&_input]:font-mono [&_input]:text-body'
              overlayClassName='px-3 font-mono text-body'
            >
              <VariableAutocompleteTextField
                field={field}
                placeholder='https://api.example.com/orders/{{input.orderId}}'
                suggestions={variableSuggestions}
              />
            </ChipOverlay>
          )}
        />
      </div>
    </section>
  );
}

/** Authentication — a view over the credentials header in the same `headers` map
 * (Authorization: Bearer/Basic …, or X-API-Key); the binding has no separate auth field. */
export function HttpAuthCard({
  form,
  httpHeaders,
  auth,
  authUsesSecret,
  variableSuggestions
}: {
  form: ToolEditorForm;
  httpHeaders: ToolFormValues['httpHeaders'];
  auth: ReturnType<typeof detectAuth>;
  authUsesSecret: boolean;
  variableSuggestions: VariableSuggestion[];
}) {
  return (
    <section className='bg-card border-border flex flex-col gap-3 rounded-card border px-5 py-[18px]'>
      <div className='flex items-center justify-between gap-3'>
        <h3 className='text-ink text-sm font-semibold'>Authentication</h3>
        <div className='bg-segmented-track flex gap-0.5 rounded-nav p-0.5 text-xs'>
          {AUTH_SCHEMES.map((s) => (
            <button
              key={s.value}
              type='button'
              onClick={() =>
                form.setFieldValue('httpHeaders', withAuth(httpHeaders, s.value, auth.token))
              }
              className={cn(
                'rounded-tag px-2.5 py-[3px] transition-colors',
                auth.scheme === s.value
                  ? 'bg-card text-ink font-medium'
                  : 'text-ink-3 hover:text-ink'
              )}
            >
              {s.label}
            </button>
          ))}
        </div>
      </div>
      {auth.scheme === 'NONE' ? (
        <p className='text-ink-4 text-body'>Requests are sent without credentials.</p>
      ) : (
        <div className='border-border-strong focus-within:border-primary flex h-10 items-center gap-2 rounded-input border px-3 text-body'>
          <Icons.lock size={17} className='text-ink-4 shrink-0' />
          <ChipOverlay
            value={auth.token}
            className='flex-1 [&_input]:h-8 [&_input]:border-0 [&_input]:px-0 [&_input]:font-mono [&_input]:text-body [&_input]:focus-visible:ring-0'
            overlayClassName='font-mono'
          >
            <VariableAutocompleteInlineInput
              value={auth.token}
              onChange={(token) =>
                form.setFieldValue('httpHeaders', withAuth(httpHeaders, auth.scheme, token))
              }
              placeholder='{{vars.API_TOKEN}}'
              suggestions={variableSuggestions}
            />
          </ChipOverlay>
          <span className='text-ink-4 shrink-0 text-xs'>
            {authUsesSecret ? 'Secret · hidden from the model' : 'Hidden from the model'}
          </span>
        </div>
      )}
    </section>
  );
}
