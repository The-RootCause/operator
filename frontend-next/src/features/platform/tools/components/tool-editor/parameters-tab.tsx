'use client';

import { Icons } from '@/components/icons';
import * as React from 'react';
import { PanelCard, TextLink } from '@/features/platform/agents/components/list-primitives';
import type { ToolParamBindingFormValue, ToolParamRow } from '../../schemas/tool';
import { CodeMirrorField } from './lazy-fields';
import type { EnvVarOption, StateVarOption } from './param-binding-editor';
import { ParamsBuilder } from './params-builder';
import type { ToolEditorForm } from './use-tool-editor-form';

/** The four parameter binding sources, as the design's legend cards. Static explanation. */
const SOURCE_LEGEND: { title: string; body: string; icon: React.ReactNode }[] = [
  {
    title: 'Agent decides',
    body: 'The model fills it from the chat',
    icon: <Icons.agents size={20} className='text-brand' />
  },
  {
    title: 'Conversation state',
    body: 'Known about this user',
    icon: <Icons.database size={20} className='text-primary' />
  },
  {
    title: 'Variable',
    body: 'Fixed per environment',
    icon: <Icons.braces size={20} className='text-ink-2' />
  },
  {
    title: 'Secret',
    body: 'Never shown to the model',
    icon: <Icons.lock size={20} className='text-ink-2' />
  }
];

/**
 * The design's three-line summary of the function spec the model receives: name, each
 * exposed parameter's type, and the required list — descriptions are left out to keep it scannable
 * (the full JSON is in the block's `title`). Top-level keys and parameter names in brand-bright.
 */
function specKey(k: string) {
  return <span className='text-brand-bright'>&quot;{k}&quot;</span>;
}

function CompactModelSpec({ name, params }: { name: string; params: ToolParamRow[] }) {
  const named = params.filter((p) => p.name.trim());
  const required = named.filter((p) => p.required).map((p) => `"${p.name.trim()}"`);
  return (
    <>
      {'{ '}
      {specKey('name')}: &quot;{name}&quot;,{'\n  '}
      {specKey('parameters')}: {'{ '}
      {named.map((p, i) => (
        <React.Fragment key={p.name}>
          {i > 0 && ', '}
          {specKey(p.name.trim())}: {'{ '}&quot;type&quot;: &quot;{p.type}&quot;{' }'}
        </React.Fragment>
      ))}
      {named.length > 0 ? ' }' : '}'}
      {required.length > 0 && (
        <>
          ,{'\n  '}
          {specKey('required')}: [{required.join(', ')}]
        </>
      )}
      {' }'}
    </>
  );
}

/** Parameters tab: source legend, the structured builder or raw JSON Schema, and "What the model sees". */
export function ParametersTab({
  form,
  params,
  paramBindings,
  useAdvancedSchema,
  onToggleAdvanced,
  envVarOptions,
  stateVarOptions,
  modelSpec,
  visibleParams
}: {
  form: ToolEditorForm;
  params: ToolParamRow[];
  paramBindings: Record<string, ToolParamBindingFormValue>;
  useAdvancedSchema: boolean;
  onToggleAdvanced: (next: boolean) => void;
  envVarOptions: EnvVarOption[];
  stateVarOptions: StateVarOption[];
  modelSpec: { name: string; parameters: Record<string, unknown> };
  visibleParams: ToolParamRow[];
}) {
  return (
    <div className='flex flex-col gap-4'>
      <div className='grid grid-cols-2 gap-3 text-meta lg:grid-cols-4'>
        {SOURCE_LEGEND.map((s) => (
          <div
            key={s.title}
            className='bg-card border-border flex gap-2.5 rounded-tile border px-3.5 py-3'
          >
            <span className='flex shrink-0'>{s.icon}</span>
            <span className='flex min-w-0 flex-col gap-0.5'>
              <span className='text-ink font-semibold'>{s.title}</span>
              <span className='text-ink-3'>{s.body}</span>
            </span>
          </div>
        ))}
      </div>

      <PanelCard
        title={<span className='font-semibold'>Parameters</span>}
        bodyClassName='px-5 py-[18px]'
        action={
          <span className='flex items-center gap-4'>
            <TextLink onClick={() => onToggleAdvanced(!useAdvancedSchema)}>
              <Icons.code size={16} />
              {useAdvancedSchema ? 'Structured editor' : 'JSON Schema'}
            </TextLink>
            {!useAdvancedSchema && (
              <TextLink
                onClick={() =>
                  form.setFieldValue('params', [
                    ...params,
                    { name: '', type: 'string', description: '', required: false }
                  ])
                }
              >
                <Icons.add size={16} />
                Add parameter
              </TextLink>
            )}
          </span>
        }
      >
        {useAdvancedSchema ? (
          <form.Field
            name='jsonSchemaText'
            children={(field) => (
              <CodeMirrorField
                language='json'
                rows={14}
                value={field.state.value}
                onBlur={field.handleBlur}
                onChange={field.handleChange}
              />
            )}
          />
        ) : (
          <ParamsBuilder
            form={form}
            params={params}
            paramBindings={paramBindings}
            environmentVariables={envVarOptions}
            stateVariables={stateVarOptions}
          />
        )}
      </PanelCard>

      <div className='bg-card border-border flex flex-col gap-4 rounded-card border px-5 py-4 lg:flex-row'>
        <div className='flex flex-1 flex-col gap-2'>
          <div className='text-ink flex items-center gap-1.5 text-sm font-semibold'>
            <Icons.agents size={18} className='text-brand' />
            What the model sees
          </div>
          <p className='text-ink-3 text-meta'>
            Only agent-decided parameters are exposed. Others are filled in by the platform.
          </p>
        </div>
        <pre
          className='bg-inverse text-inverse-foreground m-0 max-h-[280px] flex-[1.4] overflow-auto rounded-input px-3.5 py-3 font-mono text-label leading-[1.7] whitespace-pre-wrap'
          title={JSON.stringify(modelSpec, null, 2)}
        >
          <CompactModelSpec name={modelSpec.name} params={visibleParams} />
        </pre>
      </div>
    </div>
  );
}
