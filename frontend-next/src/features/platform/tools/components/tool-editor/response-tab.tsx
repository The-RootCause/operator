'use client';

import { Icons } from '@/components/icons';
import { AutoComplete, Button, Input } from 'antd';
import { PanelCard } from '@/features/platform/agents/components/list-primitives';
import { RowLabel } from './labels';
import type { StateVarOption } from './param-binding-editor';
import type { ToolEditorForm } from './use-tool-editor-form';

/** Response tab (HTTP only): JSON response paths → conversation state keys, each with an optional fallback. */
export function ResponseTab({
  form,
  stateVarOptions
}: {
  form: ToolEditorForm;
  stateVarOptions: StateVarOption[];
}) {
  return (
    <div className='grid max-w-[880px] grid-cols-1 gap-5'>
      <PanelCard
        inlineHeader
        title={<span className='font-semibold'>Response mapping</span>}
        action={<span className='text-ink-4 text-xs'>JSON response → conversation state</span>}
      >
        <form.Field
          name='httpResponseMapping'
          mode='array'
          children={(field) => (
            <div className='flex flex-col gap-2'>
              {field.state.value.length > 0 && (
                <div className='grid grid-cols-[minmax(0,1fr)_200px_150px_32px] gap-2'>
                  <RowLabel>Response path</RowLabel>
                  <RowLabel>State key</RowLabel>
                  <RowLabel>Fallback</RowLabel>
                </div>
              )}
              {field.state.value.map((_, i) => (
                <div
                  key={i}
                  className='grid grid-cols-[minmax(0,1fr)_200px_150px_32px] items-center gap-2'
                >
                  <form.Field
                    name={`httpResponseMapping[${i}].responsePath`}
                    children={(sub) => (
                      <Input
                        value={sub.state.value}
                        onChange={(e) => sub.handleChange(e.target.value)}
                        placeholder='order.status'
                        className='font-mono'
                      />
                    )}
                  />
                  <form.Field
                    name={`httpResponseMapping[${i}].stateKey`}
                    children={(sub) => (
                      <AutoComplete
                        options={stateVarOptions.map((v) => ({
                          value: v.key,
                          label: v.description ? `${v.key} — ${v.description}` : v.key
                        }))}
                        value={sub.state.value}
                        onChange={sub.handleChange}
                        placeholder='state key'
                      />
                    )}
                  />
                  <form.Field
                    name={`httpResponseMapping[${i}].fallback`}
                    children={(sub) => (
                      <Input
                        value={sub.state.value}
                        onChange={(e) => sub.handleChange(e.target.value)}
                        placeholder='optional'
                      />
                    )}
                  />
                  <Button
                    type='text'
                    size='small'
                    icon={<Icons.close size={14} />}
                    aria-label='Remove mapping'
                    onClick={() => field.removeValue(i)}
                  />
                </div>
              ))}
              <Button
                type='dashed'
                size='small'
                icon={<Icons.add size={14} />}
                onClick={() => field.pushValue({ responsePath: '', stateKey: '', fallback: '' })}
                style={{ alignSelf: 'flex-start' }}
              >
                Add mapping
              </Button>
            </div>
          )}
        />
      </PanelCard>
    </div>
  );
}
