'use client';

import { AutoComplete, Input, Select, Tooltip } from 'antd';
import { SYSTEM_VARIABLES } from '@/lib/system-variables';
import {
  EMPTY_PARAM_BINDING,
  PARAM_SOURCE_OPTIONS,
  type ToolParamBindingFormValue
} from '../../schemas/tool';
import { FieldLabel } from './labels';

export type EnvVarOption = { key: string; isSecret: boolean };
export type StateVarOption = { key: string; description: string | null };

/** One parameter's binding-source picker + the lookup-key/fallback inputs that source needs — mirrors `subagent-detail-view.tsx`'s `ParamBindingRow` (same visual pattern), minus the grant-only `CALLER` source, which doesn't apply to a tool's own default bindings. */
export function ParamBindingEditor({
  binding,
  environmentVariables,
  stateVariables,
  onChange
}: {
  binding: ToolParamBindingFormValue;
  environmentVariables: EnvVarOption[];
  stateVariables: StateVarOption[];
  onChange: (next: ToolParamBindingFormValue) => void;
}) {
  return (
    <div className='flex flex-wrap items-end gap-3'>
      <div className='flex flex-col gap-1'>
        <FieldLabel>Source</FieldLabel>
        <Select
          size='small'
          className='w-[150px]'
          value={binding.source}
          onChange={(value) => onChange({ ...EMPTY_PARAM_BINDING, source: value })}
          options={PARAM_SOURCE_OPTIONS}
        />
      </div>
      {binding.source === 'STATE' && (
        <>
          <div className='flex w-[180px] flex-col gap-1'>
            <FieldLabel>State key</FieldLabel>
            <AutoComplete
              size='small'
              options={stateVariables.map((v) => ({
                value: v.key,
                label: v.description ? `${v.key} — ${v.description}` : v.key
              }))}
              value={binding.stateKey}
              onChange={(value) => onChange({ ...binding, stateKey: value })}
              placeholder='conversation state key'
            />
          </div>
          <div className='flex min-w-[180px] flex-1 flex-col gap-1'>
            <FieldLabel>Fallback value (optional)</FieldLabel>
            <Tooltip
              title={
                binding.fallback
                  ? `Fallback: ${binding.fallback}`
                  : "Used when the state key above is unset at call time — the model's own argument is still the last resort after that."
              }
            >
              <Input
                size='small'
                placeholder='used if the state key above is unset'
                value={binding.fallback}
                onChange={(e) => onChange({ ...binding, fallback: e.target.value })}
              />
            </Tooltip>
          </div>
        </>
      )}
      {binding.source === 'SYSTEM' && (
        <>
          <div className='flex w-[200px] flex-col gap-1'>
            <FieldLabel>System variable</FieldLabel>
            <Select
              size='small'
              value={binding.systemKey || undefined}
              onChange={(value: string) => onChange({ ...binding, systemKey: value })}
              placeholder='system variable'
              options={SYSTEM_VARIABLES.map((v) => ({
                value: v.name,
                label: `system.${v.name}`,
                title: v.description
              }))}
            />
          </div>
          <div className='flex min-w-[180px] flex-1 flex-col gap-1'>
            <FieldLabel>Fallback value (optional)</FieldLabel>
            <Input
              size='small'
              placeholder='used if the value is null (e.g. locale)'
              value={binding.fallback}
              onChange={(e) => onChange({ ...binding, fallback: e.target.value })}
            />
          </div>
        </>
      )}
      {(binding.source === 'GLOBAL' || binding.source === 'SECRET') && (
        <div className='flex min-w-[200px] flex-1 flex-col gap-1'>
          <FieldLabel>{binding.source === 'SECRET' ? 'Secret key' : 'Variable key'}</FieldLabel>
          <AutoComplete
            size='small'
            options={environmentVariables
              .filter((v) => (binding.source === 'SECRET' ? v.isSecret : true))
              .map((v) => ({ value: v.key }))}
            value={binding.varKey}
            onChange={(value) => onChange({ ...binding, varKey: value })}
            placeholder={binding.source === 'SECRET' ? 'secret variable key' : 'variable key'}
          />
        </div>
      )}
    </div>
  );
}
