'use client';

import { Icons } from '@/components/icons';
import { Button, Input, Segmented } from 'antd';
import * as React from 'react';
import { CardLink, Mono } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import type { VariableSuggestion } from '@/components/forms/fields/variable-autocomplete/variable-autocomplete';
import { BODY_TYPE_OPTIONS, type ToolFormValues } from '../../schemas/tool';
import { ChipOverlay, TemplateChips } from '../request-tab-parts';
import { VariableAutocompleteInlineInput, VariableAutocompleteTextareaField } from './lazy-fields';
import type { ToolEditorForm } from './use-tool-editor-form';

export type RequestSection = 'headers' | 'query' | 'body';

/** "Body none" / "Body json" — the request card's tab meta. */
const BODY_TYPE_SHORT: Record<ToolFormValues['httpBodyType'], string> = {
  JSON: 'json',
  FORM_URLENCODED: 'form',
  RAW: 'raw',
  NONE: 'none'
};

/** 34px mono header cell: hairline border, 7px radius, 12.5px JetBrains Mono. */
const HEADER_CELL =
  'min-w-0 [&_input]:border-border [&_input]:h-[34px] [&_input]:rounded-button [&_input]:px-2.5 [&_input]:font-mono [&_input]:text-meta';

/** The dashed "new header" ghost cell. */
const GHOST_CELL =
  'border-border-strong text-ink-5 hover:border-primary-border hover:text-ink-4 flex h-[34px] items-center rounded-button border border-dashed px-2.5 text-left transition-colors';

/** Request tab (HTTP): the Headers / Query / Body card. */
export function HttpRequestSectionCard({
  form,
  requestSection,
  onRequestSectionChange,
  httpBodyType,
  authIndex,
  plainHeaderCount,
  queryPairs,
  onFormatJsonBody,
  variableSuggestions
}: {
  form: ToolEditorForm;
  requestSection: RequestSection;
  onRequestSectionChange: (section: RequestSection) => void;
  httpBodyType: ToolFormValues['httpBodyType'];
  /** Index of the credentials header (edited by the Authentication card, hidden here), or -1. */
  authIndex: number;
  plainHeaderCount: number;
  queryPairs: (readonly [string, string])[];
  onFormatJsonBody: () => void;
  variableSuggestions: VariableSuggestion[];
}) {
  return (
    <section className='bg-card border-border flex flex-col rounded-card border'>
      <div className='border-sidebar flex items-center gap-5 border-b px-5 py-3.5 text-body'>
        {(
          [
            ['headers', 'Headers', String(plainHeaderCount)],
            ['query', 'Query', String(queryPairs.length)],
            ['body', 'Body', BODY_TYPE_SHORT[httpBodyType]]
          ] as const
        ).map(([key, label, meta]) => (
          <button
            key={key}
            type='button'
            onClick={() => onRequestSectionChange(key)}
            className={cn(
              requestSection === key ? 'text-ink font-semibold' : 'text-ink-3 hover:text-ink'
            )}
          >
            {label} <span className='text-ink-5 font-normal'>{meta}</span>
          </button>
        ))}
        {requestSection === 'body' && (
          <span className='ml-auto flex items-center gap-2'>
            {httpBodyType === 'JSON' && <CardLink onClick={onFormatJsonBody}>Format</CardLink>}
            {httpBodyType === 'RAW' && (
              <form.Field
                name='httpBodyContentType'
                children={(field) => (
                  <Input
                    size='small'
                    style={{ width: 200 }}
                    placeholder='Content-Type: text/plain'
                    value={field.state.value}
                    onChange={(e) => field.handleChange(e.target.value)}
                  />
                )}
              />
            )}
            <form.Field
              name='httpBodyType'
              children={(field) => (
                <Segmented
                  size='small'
                  value={field.state.value}
                  onChange={(v) => field.handleChange(v as ToolFormValues['httpBodyType'])}
                  options={BODY_TYPE_OPTIONS}
                />
              )}
            />
          </span>
        )}
      </div>

      {requestSection === 'headers' && (
        <form.Field
          name='httpHeaders'
          mode='array'
          children={(field) => (
            <div className='grid grid-cols-[220px_minmax(0,1fr)_32px] items-center gap-2 px-5 py-3.5 text-body'>
              {field.state.value.map((_, i) =>
                i === authIndex ? null : (
                  <React.Fragment key={i}>
                    <form.Field
                      name={`httpHeaders[${i}].key`}
                      children={(sub) => (
                        <div className={HEADER_CELL}>
                          <VariableAutocompleteInlineInput
                            value={sub.state.value}
                            onChange={sub.handleChange}
                            placeholder='Header name'
                            suggestions={variableSuggestions}
                          />
                        </div>
                      )}
                    />
                    <form.Field
                      name={`httpHeaders[${i}].value`}
                      children={(sub) => (
                        <ChipOverlay
                          value={sub.state.value}
                          className={HEADER_CELL}
                          overlayClassName='px-2.5 font-mono text-meta'
                        >
                          <VariableAutocompleteInlineInput
                            value={sub.state.value}
                            onChange={sub.handleChange}
                            placeholder='Value or {{ to insert a variable'
                            suggestions={variableSuggestions}
                          />
                        </ChipOverlay>
                      )}
                    />
                    <button
                      type='button'
                      aria-label='Remove header'
                      onClick={() => field.removeValue(i)}
                      className='text-ink-5 hover:text-ink flex justify-center'
                    >
                      <Icons.close size={18} />
                    </button>
                  </React.Fragment>
                )
              )}
              {/* Ghost row — clicking either cell starts a new header (design's dashed row). */}
              <button
                type='button'
                onClick={() => field.pushValue({ key: '', value: '' })}
                className={GHOST_CELL}
              >
                Header name
              </button>
              <button
                type='button'
                onClick={() => field.pushValue({ key: '', value: '' })}
                className={GHOST_CELL}
              >
                Value or type {'{{'} to insert a variable
              </button>
              <span />
            </div>
          )}
        />
      )}

      {requestSection === 'query' && (
        <div className='flex flex-col gap-2 px-5 py-3.5 text-body'>
          {queryPairs.map(([k, v], i) => (
            <div key={i} className='grid grid-cols-[220px_minmax(0,1fr)] items-center gap-2'>
              <div
                className={cn(HEADER_CELL, 'flex h-[34px] items-center px-2.5 font-mono text-meta')}
              >
                {k}
              </div>
              <div
                className={cn(
                  HEADER_CELL,
                  'flex h-[34px] items-center gap-[3px] overflow-hidden px-2.5 font-mono text-meta'
                )}
              >
                <TemplateChips text={v} />
              </div>
            </div>
          ))}
          <p className='text-ink-4 text-xs'>
            {queryPairs.length === 0
              ? 'No query parameters. Add them to the endpoint URL, e.g. ?status={{input.status}}.'
              : 'Query parameters are part of the endpoint URL — edit them there.'}
          </p>
        </div>
      )}

      {requestSection === 'body' && httpBodyType === 'NONE' && (
        <p className='text-ink-4 px-5 py-4 text-body'>No request body will be sent.</p>
      )}
      {requestSection === 'body' && httpBodyType === 'FORM_URLENCODED' && (
        <form.Field
          name='httpFormBody'
          mode='array'
          children={(field) => (
            <div className='flex flex-col gap-2 p-5'>
              {field.state.value.map((_, i) => (
                <div
                  key={i}
                  className='grid grid-cols-[minmax(0,2fr)_minmax(0,3fr)_32px] items-center gap-2'
                >
                  <form.Field
                    name={`httpFormBody[${i}].key`}
                    children={(sub) => (
                      <VariableAutocompleteInlineInput
                        value={sub.state.value}
                        onChange={sub.handleChange}
                        placeholder='Field name'
                        suggestions={variableSuggestions}
                      />
                    )}
                  />
                  <form.Field
                    name={`httpFormBody[${i}].value`}
                    children={(sub) => (
                      <VariableAutocompleteInlineInput
                        value={sub.state.value}
                        onChange={sub.handleChange}
                        placeholder='Field value'
                        suggestions={variableSuggestions}
                      />
                    )}
                  />
                  <Button
                    type='text'
                    size='small'
                    icon={<Icons.close size={14} />}
                    aria-label='Remove field'
                    onClick={() => field.removeValue(i)}
                  />
                </div>
              ))}
              <Button
                type='dashed'
                size='small'
                icon={<Icons.add size={14} />}
                onClick={() => field.pushValue({ key: '', value: '' })}
                style={{ alignSelf: 'flex-start' }}
              >
                Add field
              </Button>
              <p className='text-ink-4 text-xs'>
                Sent as <Mono>application/x-www-form-urlencoded</Mono> key=value pairs, each value
                templated.
              </p>
            </div>
          )}
        />
      )}
      {requestSection === 'body' && (httpBodyType === 'RAW' || httpBodyType === 'JSON') && (
        <div className='px-2 py-2'>
          <form.Field
            name='httpBody'
            children={(field) => (
              <VariableAutocompleteTextareaField
                field={field}
                rows={8}
                language={httpBodyType === 'JSON' ? 'json' : 'xml'}
                borderless
                placeholder={
                  httpBodyType === 'JSON'
                    ? '{"customerId": "{{input.customerId}}"}'
                    : '<order id="{{input.orderId}}"/>'
                }
                suggestions={variableSuggestions}
              />
            )}
          />
        </div>
      )}
    </section>
  );
}
