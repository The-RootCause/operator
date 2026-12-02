'use client';

/** One step of a function in the editor: header (id, type, order/remove) + type-specific fields. */
import * as React from 'react';
import { Dropdown, Input, InputNumber, Select, Switch, Tooltip } from 'antd';
import type { MenuProps } from 'antd';
import { Icons, type Icon } from '@/components/icons';
import { IconTile, Pill, type PillTone } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import type { FunctionStepType } from '@/types/platform';
import {
  HTTP_METHODS,
  STEP_TYPE_HINT,
  STEP_TYPE_LABEL,
  STEP_TYPES,
  uid,
  type StepForm
} from '../lib/definition';
import {
  Field,
  JsonTextarea,
  KvEditor,
  SchemaEditor,
  TargetSelect,
  TemplateTextarea
} from './step-fields';
import { ServiceIcon } from '@/components/icons/type-icons';

export const STEP_ICON: Record<FunctionStepType, Icon> = {
  llm: Icons.sparkles,
  if: Icons.altRoute,
  switch: Icons.callSplit,
  transform: Icons.transform,
  set_state: Icons.dataObject,
  call_tool: Icons.toolsCrossed,
  webhook: Icons.webhook,
  end: Icons.stopCircle
};

export const STEP_TONE: Record<FunctionStepType, PillTone> = {
  llm: 'brand',
  if: 'primary',
  switch: 'primary',
  transform: 'neutral',
  set_state: 'success',
  call_tool: 'warning',
  webhook: 'warning',
  end: 'inverse'
};

export function StepTypeTile({ type, size = 28 }: { type: FunctionStepType; size?: number }) {
  const I = STEP_ICON[type] ?? Icons.bolt;
  return (
    <IconTile tone={STEP_TONE[type] ?? 'neutral'} size={size}>
      <I size={Math.round(size * 0.6)} />
    </IconTile>
  );
}

function renderStepTypeOption(o: { value?: string | number | null }) {
  return (
    <div className='flex flex-col py-0.5'>
      <span className='text-ink'>{STEP_TYPE_LABEL[o.value as FunctionStepType]}</span>
      <span className='text-ink-4 text-caption whitespace-normal'>
        {STEP_TYPE_HINT[o.value as FunctionStepType]}
      </span>
    </div>
  );
}

export interface StepCardProps {
  step: StepForm;
  index: number;
  total: number;
  isStart: boolean;
  stepIds: string[];
  /** Issues for this step keyed by field path (`next`, `cases.0.next`, `output.schema`, …). `''` = step-level. */
  issues: Record<string, string[]>;
  modelOptions: { value: string; label: React.ReactNode }[];
  modelsLoading?: boolean;
  toolOptions: { value: string; label: React.ReactNode }[];
  toolsLoading?: boolean;
  /** Context paths usable in this step's templates/expressions. */
  vars: string[];
  onChange: (patch: Partial<StepForm>) => void;
  onChangeType: (type: FunctionStepType) => void;
  onMove: (delta: -1 | 1) => void;
  onRemove: () => void;
  onDuplicate: () => void;
}

export function StepCard(props: StepCardProps) {
  const { step, index, total, isStart, issues, onChange } = props;
  const [collapsed, setCollapsed] = React.useState(false);
  const issueCount = Object.values(issues).reduce((n, list) => n + list.length, 0);
  const err = (field: string) => issues[field];

  const menu: MenuProps['items'] = [
    { key: 'up', label: 'Move up', icon: <Icons.arrowUp size={14} />, disabled: index === 0 },
    {
      key: 'down',
      label: 'Move down',
      icon: <Icons.arrowDown size={14} />,
      disabled: index === total - 1
    },
    { key: 'dup', label: 'Duplicate', icon: <Icons.copy size={14} /> },
    { type: 'divider' },
    { key: 'remove', label: 'Remove step', icon: <Icons.trash size={14} />, danger: true }
  ];

  return (
    <section
      id={`step-${step.uid}`}
      className={cn(
        'bg-card border-border flex min-w-0 flex-col rounded-card border',
        issueCount > 0 && 'border-danger-border'
      )}
    >
      <header className='border-surface-sunken flex min-w-0 items-start gap-2 border-b px-4 py-3 sm:px-5'>
        <div className='flex min-w-0 flex-1 flex-wrap items-center gap-2.5'>
          <span className='text-ink-5 w-5 shrink-0 text-right font-mono text-caption'>
            {index + 1}
          </span>
          <StepTypeTile type={step.type} />
          <Input
            value={step.id}
            onChange={(e) => onChange({ id: e.target.value })}
            placeholder='step_id'
            status={err('id') ? 'error' : undefined}
            className='w-36 min-w-0 font-mono text-xs'
            aria-label='Step id'
          />
          <Select
            value={step.type}
            onChange={(t: FunctionStepType) => props.onChangeType(t)}
            className='w-36'
            popupMatchSelectWidth={280}
            aria-label='Step type'
            options={STEP_TYPES.map((t) => ({
              value: t,
              label: STEP_TYPE_LABEL[t],
              title: STEP_TYPE_HINT[t]
            }))}
            optionRender={renderStepTypeOption}
          />
          {isStart && (
            <Pill tone='primary' shape='badge'>
              Start
            </Pill>
          )}
          {issueCount > 0 && (
            <Pill tone='danger' shape='badge' icon={<Icons.alertCircle size={12} />}>
              {issueCount} {issueCount === 1 ? 'issue' : 'issues'}
            </Pill>
          )}
        </div>
        <div className='flex shrink-0 items-center gap-1 pt-0.5'>
          <Tooltip title={collapsed ? 'Expand' : 'Collapse'}>
            <button
              type='button'
              onClick={() => setCollapsed((c) => !c)}
              aria-label={collapsed ? 'Expand step' : 'Collapse step'}
              className='text-ink-4 hover:bg-hover-wash hover:text-ink rounded-nav flex size-7 items-center justify-center'
            >
              <Icons.chevronDown
                size={18}
                className={cn('transition-transform', collapsed && '-rotate-90')}
              />
            </button>
          </Tooltip>
          <Dropdown
            trigger={['click']}
            placement='bottomRight'
            menu={{
              items: menu,
              onClick: ({ key }) => {
                if (key === 'up') props.onMove(-1);
                else if (key === 'down') props.onMove(1);
                else if (key === 'dup') props.onDuplicate();
                else if (key === 'remove') props.onRemove();
              }
            }}
          >
            <button
              type='button'
              aria-label='Step actions'
              className='text-ink-4 hover:bg-hover-wash hover:text-ink rounded-nav flex size-7 items-center justify-center'
            >
              <Icons.dots size={18} />
            </button>
          </Dropdown>
        </div>
      </header>
      {err('id') && (
        <div className='text-danger-text px-5 pt-2 text-caption'>{err('id')?.join(' · ')}</div>
      )}
      {err('') && (
        <div className='text-danger-text px-5 pt-2 text-caption'>{err('')?.join(' · ')}</div>
      )}
      {!collapsed && (
        <div className='flex min-w-0 flex-col gap-4 px-4 py-4 sm:px-5'>
          <StepBody {...props} />
        </div>
      )}
    </section>
  );
}

function StepBody({
  step,
  stepIds,
  issues,
  onChange,
  modelOptions,
  modelsLoading,
  toolOptions,
  toolsLoading,
  vars
}: StepCardProps) {
  const err = (field: string) => issues[field];
  const nextField = (
    <Field
      label='Next step'
      hint='Leave empty to end the run with this step’s output.'
      error={err('next')}
    >
      <TargetSelect
        value={step.next}
        onChange={(next) => onChange({ next })}
        stepIds={stepIds}
        selfId={step.id}
        error={!!err('next')}
      />
    </Field>
  );
  const exprVars = vars;

  switch (step.type) {
    case 'llm':
      return (
        <>
          <div className='grid grid-cols-1 gap-4 sm:grid-cols-[minmax(0,1fr)_120px_120px]'>
            <Field label='Model config' required error={err('modelConfig')}>
              <Select
                value={step.modelConfig || undefined}
                onChange={(v) => onChange({ modelConfig: v ?? '' })}
                options={
                  step.modelConfig && !modelOptions.some((o) => o.value === step.modelConfig)
                    ? [
                        ...modelOptions,
                        {
                          value: step.modelConfig,
                          label: <span className='font-mono'>{step.modelConfig}</span>
                        }
                      ]
                    : modelOptions
                }
                loading={modelsLoading}
                placeholder='Pick a model'
                showSearch
                optionFilterProp='title'
                status={err('modelConfig') ? 'error' : undefined}
                className='w-full'
              />
            </Field>
            <Field label='Temperature'>
              <InputNumber
                value={step.temperature}
                onChange={(v) => onChange({ temperature: v ?? null })}
                min={0}
                max={2}
                step={0.1}
                placeholder='Model'
                className='w-full'
              />
            </Field>
            <Field label='Max tokens'>
              <InputNumber
                value={step.maxTokens}
                onChange={(v) => onChange({ maxTokens: v ?? null })}
                min={1}
                step={100}
                placeholder='Model'
                className='w-full'
              />
            </Field>
          </div>
          <Field label='System' hint='Optional.'>
            <TemplateTextarea
              value={step.system}
              onChange={(system) => onChange({ system })}
              vars={[]}
              minRows={2}
              placeholder='You are a QA analyst.'
            />
          </Field>
          <Field label='Prompt' required error={err('prompt')}>
            <TemplateTextarea
              value={step.prompt}
              onChange={(prompt) => onChange({ prompt })}
              vars={vars}
              minRows={5}
              error={!!err('prompt')}
              placeholder={'Transcript:\n{{ transcript.text }}'}
            />
          </Field>
          <div className='border-border flex flex-col gap-3 rounded-input border p-3'>
            <label className='flex items-center gap-2.5'>
              <Switch
                size='small'
                checked={step.structured}
                onChange={(structured) => onChange({ structured })}
              />
              <span className='text-ink text-body font-medium'>Structured output</span>
              <span className='text-ink-4 text-meta'>
                {step.structured ? 'Parsed JSON' : 'Output is the raw string'}
              </span>
            </label>
            {step.structured && (
              <>
                <SchemaEditor
                  value={step.schemaText}
                  onChange={(schemaText) => onChange({ schemaText })}
                  error={err('output.schema')}
                />
                <Field
                  label='Retries on invalid JSON'
                  hint='0–3, default 1.'
                  error={err('output.retries')}
                  className='max-w-[200px]'
                >
                  <InputNumber
                    value={step.retries}
                    onChange={(v) => onChange({ retries: v ?? null })}
                    min={0}
                    max={3}
                    placeholder='1'
                    className='w-full'
                  />
                </Field>
              </>
            )}
          </div>
          {nextField}
        </>
      );
    case 'if':
      return (
        <>
          <Field label='When (JSONata)' required error={err('when')}>
            <TemplateTextarea
              value={step.when}
              onChange={(when) => onChange({ when })}
              vars={exprVars}
              wrapInBraces={false}
              minRows={1}
              error={!!err('when')}
              placeholder="steps.classify.resolved = false and state.tier = 'gold'"
            />
          </Field>
          <div className='grid grid-cols-1 gap-4 sm:grid-cols-2'>
            <Field label='Then' required error={err('then')}>
              <TargetSelect
                value={step.thenTarget}
                onChange={(thenTarget) => onChange({ thenTarget })}
                stepIds={stepIds}
                selfId={step.id}
                emptyLabel='Pick a step'
                error={!!err('then')}
              />
            </Field>
            <Field label='Else' hint='Empty ends the run.' error={err('else')}>
              <TargetSelect
                value={step.elseTarget}
                onChange={(elseTarget) => onChange({ elseTarget })}
                stepIds={stepIds}
                selfId={step.id}
                error={!!err('else')}
              />
            </Field>
          </div>
        </>
      );
    case 'switch':
      return (
        <>
          <div className='flex flex-col gap-3'>
            <span className='text-ink-2 text-meta font-medium'>Cases — first match wins</span>
            {err('cases') && (
              <span className='text-danger-text text-caption'>{err('cases')?.join(' · ')}</span>
            )}
            {step.cases.map((c, ci) => {
              const setCase = (patch: Partial<typeof c>) =>
                onChange({ cases: step.cases.map((x, j) => (j === ci ? { ...x, ...patch } : x)) });
              return (
                <div
                  key={c.uid}
                  className='border-border bg-surface-subtle flex min-w-0 flex-col gap-2 rounded-input border p-3'
                >
                  <div className='flex items-center gap-2'>
                    <span className='text-ink-4 font-mono text-caption'>case {ci}</span>
                    <span className='flex-1' />
                    <button
                      type='button'
                      aria-label='Remove case'
                      onClick={() => onChange({ cases: step.cases.filter((_, j) => j !== ci) })}
                      className='text-ink-4 hover:text-danger-text rounded-nav flex size-6 items-center justify-center'
                    >
                      <Icons.close size={15} />
                    </button>
                  </div>
                  <div className='grid grid-cols-1 gap-2 sm:grid-cols-[minmax(0,1fr)_200px]'>
                    <Field label='When' error={err(`cases.${ci}.when`)}>
                      <Input
                        value={c.when}
                        onChange={(e) => setCase({ when: e.target.value })}
                        placeholder='steps.classify.resolved = false'
                        status={err(`cases.${ci}.when`) ? 'error' : undefined}
                        className='font-mono text-xs'
                      />
                    </Field>
                    <Field label='Go to' error={err(`cases.${ci}.next`)}>
                      <TargetSelect
                        value={c.next}
                        onChange={(next) => setCase({ next })}
                        stepIds={stepIds}
                        selfId={step.id}
                        emptyLabel='Pick a step'
                        error={!!err(`cases.${ci}.next`)}
                      />
                    </Field>
                  </div>
                </div>
              );
            })}
            <button
              type='button'
              onClick={() =>
                onChange({ cases: [...step.cases, { uid: uid('c'), when: '', next: '' }] })
              }
              className='text-primary hover:text-primary-hover inline-flex w-fit items-center gap-1 text-meta font-medium'
            >
              <Icons.add size={15} />
              Add case
            </button>
          </div>
          <Field
            label='Default'
            hint='When no case matches. Empty ends the run.'
            error={err('default')}
            className='sm:max-w-[320px]'
          >
            <TargetSelect
              value={step.default}
              onChange={(v) => onChange({ default: v })}
              stepIds={stepIds}
              selfId={step.id}
              error={!!err('default')}
            />
          </Field>
        </>
      );
    case 'transform':
      return (
        <>
          <Field
            label='Expression (JSONata)'
            required
            hint='The expression’s value is this step’s output.'
            error={err('expression')}
          >
            <TemplateTextarea
              value={step.expression}
              onChange={(expression) => onChange({ expression })}
              vars={exprVars}
              wrapInBraces={false}
              minRows={3}
              error={!!err('expression')}
              placeholder="{ 'resolved': steps.classify.resolved, 'turns': $count(transcript.messages) }"
            />
          </Field>
          {nextField}
        </>
      );
    case 'set_state':
      return (
        <>
          <Field
            label='Values'
            hint='Merged into the transcript’s state. JSON literals (true, 42) keep their type.'
            error={err('values')}
          >
            <KvEditor
              rows={step.values}
              onChange={(values) => onChange({ values })}
              keyPlaceholder='state key'
              addLabel='Add value'
            />
          </Field>
          <VarHint vars={vars} />
          {nextField}
        </>
      );
    case 'call_tool':
      return (
        <>
          <Field label='Tool' required error={err('tool')}>
            <Select
              value={step.tool || undefined}
              onChange={(v) => onChange({ tool: v ?? '' })}
              options={
                step.tool && !toolOptions.some((o) => o.value === step.tool)
                  ? [
                      ...toolOptions,
                      {
                        value: step.tool,
                        label: (
                          <span className='text-danger-text font-mono'>{step.tool} (missing)</span>
                        )
                      }
                    ]
                  : toolOptions
              }
              loading={toolsLoading}
              showSearch
              placeholder='Pick a tool'
              status={err('tool') ? 'error' : undefined}
              className='w-full sm:max-w-[360px]'
            />
          </Field>
          <Field label='Arguments' hint='Templated; secrets.* resolves here.' error={err('args')}>
            <KvEditor
              rows={step.args}
              onChange={(args) => onChange({ args })}
              keyPlaceholder='argument'
              addLabel='Add argument'
            />
          </Field>
          <VarHint vars={[...vars, 'secrets.NAME']} />
          {nextField}
        </>
      );
    case 'webhook':
      return (
        <>
          <div className='grid grid-cols-1 gap-4 sm:grid-cols-[120px_minmax(0,1fr)]'>
            <Field label='Method'>
              <Select
                value={step.method || 'POST'}
                onChange={(method) => onChange({ method })}
                options={HTTP_METHODS.map((m) => ({ value: m, label: m }))}
              />
            </Field>
            <Field label='URL' required error={err('url')}>
              <Input
                value={step.url}
                prefix={<ServiceIcon url={step.url} size={14} fallback={<Icons.link size={14} className='text-ink-4' />} />}
                onChange={(e) => onChange({ url: e.target.value })}
                placeholder='https://example.com/hooks/followup'
                status={err('url') ? 'error' : undefined}
                className='font-mono text-xs'
              />
            </Field>
          </div>
          <Field label='Headers' error={err('headers')}>
            <KvEditor
              rows={step.headers}
              onChange={(headers) => onChange({ headers })}
              keyPlaceholder='Header'
              valuePlaceholder='{{ secrets.TOKEN }}'
              addLabel='Add header'
            />
          </Field>
          <Field
            label='Body'
            hint='JSON (values may be templates), or a single template string.'
            error={err('body')}
          >
            <JsonTextarea
              value={step.bodyText}
              onChange={(bodyText) => onChange({ bodyText })}
              minRows={4}
              allowNonJson
              placeholder={'{ "transcriptId": "{{ transcript.id }}" }'}
            />
          </Field>
          <VarHint vars={[...vars, 'secrets.NAME']} />
          {nextField}
        </>
      );
    case 'end':
      return (
        <Field
          label='Output'
          hint='Optional template. Default: the last executed step’s output.'
          error={err('output')}
        >
          <TemplateTextarea
            value={step.outputText}
            onChange={(outputText) => onChange({ outputText })}
            vars={vars}
            minRows={2}
            placeholder='{{ steps.classify }}'
          />
        </Field>
      );
  }
}

function VarHint({ vars }: { vars: string[] }) {
  if (vars.length === 0) return null;
  return (
    <div className='text-ink-4 flex flex-wrap items-center gap-1 text-caption'>
      <span>Available:</span>
      {vars.map((v) => (
        <code
          key={v}
          className='bg-surface-sunken text-ink-3 rounded-mark px-1 font-mono'
        >{`{{ ${v} }}`}</code>
      ))}
    </div>
  );
}
