'use client';

import { Icons } from '@/components/icons';
import { Button, Input, Select, Switch, Tooltip } from 'antd';
import * as React from 'react';
import { TextLink } from '@/features/platform/agents/components/list-primitives';
import {
  EMPTY_PARAM_BINDING,
  PARAM_TYPE_OPTIONS,
  type ToolParamBindingFormValue,
  type ToolParamRow
} from '../../schemas/tool';
import { FieldLabel } from './labels';
import { ParamBindingEditor, type EnvVarOption, type StateVarOption } from './param-binding-editor';
import { ParamMappingRow } from './param-mapping-row';
import type { ToolEditorForm } from './use-tool-editor-form';

/**
 * Structured add/remove parameter list — replaces the raw "JSON Schema (params)" textarea as the
 * default editing surface (an `Advanced` toggle still exposes the raw textarea underneath for
 * anything this builder can't express, e.g. nested objects/arrays with sub-schemas). Each row is
 * name/type/description/required plus a parameter-binding Source (Agent/State/Global/Secret) —
 * `paramBindings` stays name-keyed in the form (see `schemas/tool.ts`'s header comment), so renaming
 * a row here carries its binding along to the new name.
 */
export function ParamsBuilder({
  form,
  params,
  paramBindings,
  environmentVariables,
  stateVariables
}: {
  form: ToolEditorForm;
  params: ToolParamRow[];
  paramBindings: Record<string, ToolParamBindingFormValue>;
  environmentVariables: EnvVarOption[];
  stateVariables: StateVarOption[];
}) {
  function updateRow(index: number, patch: Partial<ToolParamRow>) {
    const next = params.map((row, i) => (i === index ? { ...row, ...patch } : row));
    form.setFieldValue('params', next);
  }

  function renameRow(index: number, newName: string) {
    const oldName = params[index].name.trim();
    updateRow(index, { name: newName });
    const trimmedNew = newName.trim();
    if (oldName && trimmedNew && oldName !== trimmedNew && paramBindings[oldName]) {
      const nextBindings = { ...paramBindings };
      nextBindings[trimmedNew] = nextBindings[oldName];
      delete nextBindings[oldName];
      form.setFieldValue('paramBindings', nextBindings);
    }
  }

  function removeRow(index: number) {
    const name = params[index].name.trim();
    form.setFieldValue(
      'params',
      params.filter((_, i) => i !== index)
    );
    if (name && paramBindings[name]) {
      const nextBindings = { ...paramBindings };
      delete nextBindings[name];
      form.setFieldValue('paramBindings', nextBindings);
    }
  }

  function addRow() {
    form.setFieldValue('params', [
      ...params,
      { name: '', type: 'string', description: '', required: false }
    ]);
  }

  const [editing, setEditing] = React.useState<Set<number>>(() => new Set());
  const toggleEditing = (index: number) =>
    setEditing((prev) => {
      const next = new Set(prev);
      if (next.has(index)) next.delete(index);
      else next.add(index);
      return next;
    });

  return (
    <div className='flex flex-col gap-3.5'>
      {params.length === 0 && (
        <p className='text-ink-4 py-2 text-body'>
          No parameters yet — the model calls this tool with no arguments.
        </p>
      )}
      {params.map((row, index) => {
        const name = row.name.trim();
        const binding = (name && paramBindings[name]) || EMPTY_PARAM_BINDING;
        // A brand-new (unnamed) row opens straight into its editor.
        const isEditing = editing.has(index) || !name;
        return (
          <div key={index} className='flex flex-col gap-2'>
            <ParamMappingRow
              row={row}
              binding={binding}
              editing={isEditing}
              onToggleEdit={() => toggleEditing(index)}
            />
            {isEditing && (
              <div className='border-border bg-surface-subtle flex flex-col gap-3 rounded-tile border p-3'>
                <div className='grid grid-cols-[1fr_100px_1.4fr_74px_28px] items-end gap-2'>
                  <div className='flex flex-col gap-1'>
                    <FieldLabel>Name</FieldLabel>
                    <Input
                      size='small'
                      placeholder='parameter name'
                      value={row.name}
                      onChange={(e) => renameRow(index, e.target.value)}
                    />
                  </div>
                  <div className='flex flex-col gap-1'>
                    <FieldLabel>Type</FieldLabel>
                    <Select
                      size='small'
                      value={row.type}
                      onChange={(type) => updateRow(index, { type })}
                      options={PARAM_TYPE_OPTIONS}
                    />
                  </div>
                  <div className='flex flex-col gap-1'>
                    <FieldLabel>Description</FieldLabel>
                    <Input
                      size='small'
                      placeholder='description'
                      value={row.description}
                      onChange={(e) => updateRow(index, { description: e.target.value })}
                    />
                  </div>
                  <div className='flex flex-col gap-1'>
                    <FieldLabel>Required</FieldLabel>
                    <Tooltip title='Required — the model must supply this argument.'>
                      <Switch
                        size='small'
                        checked={row.required}
                        onChange={(required) => updateRow(index, { required })}
                      />
                    </Tooltip>
                  </div>
                  <Button
                    type='text'
                    size='small'
                    danger
                    icon={<Icons.trash size={14} />}
                    onClick={() => removeRow(index)}
                    aria-label={`Remove parameter ${row.name || index + 1}`}
                  />
                </div>
                <ParamBindingEditor
                  binding={binding}
                  environmentVariables={environmentVariables}
                  stateVariables={stateVariables}
                  onChange={(next) => {
                    if (!name) return;
                    form.setFieldValue('paramBindings', { ...paramBindings, [name]: next });
                  }}
                />
              </div>
            )}
          </div>
        );
      })}
      {params.length === 0 && (
        <TextLink onClick={addRow} className='self-start text-body'>
          <Icons.add size={16} />
          Add parameter
        </TextLink>
      )}
    </div>
  );
}
