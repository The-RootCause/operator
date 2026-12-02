'use client';

import { useQuery } from '@tanstack/react-query';
import { Button, Input, InputNumber, Segmented, Select, Switch } from 'antd';
import { Icons } from '@/components/icons';
import { providersQueryOptions } from '../../model-configs/api/queries';
import { agentModelOptionsQueryOptions, agentToolGrantsQueryOptions } from '../api/queries';
import { directToolOptions, HANDOFF_TOOL_NAME, HOP_CAP_FALLBACK_MAX, type RuntimeFormState } from '../lib/runtime-options';
import { PanelCard } from './list-primitives';
import { RuntimeSkillsSection } from './runtime-skills-section';

const { TextArea } = Input;

function FieldError({ message }: { message?: string }) {
  if (!message) return null;
  return <p className='text-danger-text text-xs'>{message}</p>;
}

function Hint({ children }: { children: React.ReactNode }) {
  return <p className='text-ink-4 text-xs leading-normal'>{children}</p>;
}

/**
 * Shared instructions + guardrails (docs/agent-routing.md): prompt layers this agent hands down to
 * every agent it delegates or transfers to, composed after each agent's own instructions. Saved with
 * the agent (agent.yaml), so they ride along with the sticky Save bar.
 */
export function SharedPromptsCard({
  sharedInstructions,
  guardrails,
  onSharedInstructionsChange,
  onGuardrailsChange,
  errors
}: {
  sharedInstructions: string;
  guardrails: string;
  onSharedInstructionsChange: (value: string) => void;
  onGuardrailsChange: (value: string) => void;
  errors: { sharedInstructionsText?: string; guardrailsText?: string };
}) {
  return (
    <PanelCard title='Shared instructions and guardrails' bodyClassName='flex flex-col gap-4 px-5 py-4'>
      <Hint>
        Both apply to this agent and are inherited by every agent below it on a delegate or transfer chain,
        after their own instructions. Guardrails come last.
      </Hint>
      <div className='flex flex-col gap-1.5'>
        <label htmlFor='agent-shared-instructions' className='text-ink text-body font-medium'>
          Shared instructions
        </label>
        <TextArea
          id='agent-shared-instructions'
          value={sharedInstructions}
          onChange={(e) => onSharedInstructionsChange(e.target.value)}
          autoSize={{ minRows: 3, maxRows: 12 }}
          placeholder='Tone, product facts, formatting rules every agent below this one should follow'
          status={errors.sharedInstructionsText ? 'error' : undefined}
          className='rounded-input font-mono text-xs'
        />
        <FieldError message={errors.sharedInstructionsText} />
      </div>
      <div className='flex flex-col gap-1.5'>
        <label htmlFor='agent-guardrails' className='text-ink text-body font-medium'>
          Guardrails
        </label>
        <TextArea
          id='agent-guardrails'
          value={guardrails}
          onChange={(e) => onGuardrailsChange(e.target.value)}
          autoSize={{ minRows: 3, maxRows: 12 }}
          placeholder='Rules that must always hold, e.g. never share internal ids'
          status={errors.guardrailsText ? 'error' : undefined}
          className='rounded-input font-mono text-xs'
        />
        <FieldError message={errors.guardrailsText} />
      </div>
    </PanelCard>
  );
}

/**
 * `runtime.retrieval`: per-agent overrides of the knowledge bases' retrieval settings (query
 * rewriting, relevance floor, weak-match threshold, LLM re-rank model). Empty = inherit.
 */
const INLINE_RETRIEVAL_PATHS = new Set([
  'retrieval.queryTransform.modelConfig',
  'retrieval.queryTransform.historyTurns',
  'retrieval.minRelevance',
  'retrieval.weakHitThreshold',
  'retrieval.llmRerankModelConfigId'
]);

function RetrievalSection({
  projectId,
  value,
  set,
  errors
}: {
  projectId: string;
  value: RuntimeFormState;
  set: (patch: Partial<RuntimeFormState>) => void;
  errors: Record<string, string>;
}) {
  const { data: chatModels } = useQuery(agentModelOptionsQueryOptions(projectId));
  const { data: providers } = useQuery(providersQueryOptions());
  const providerName = (id: string) => providers?.find((p) => p.id === id)?.label ?? id;
  const modelOptions = (emptyLabel: string, current: string) => {
    const options = [
      { value: '', label: emptyLabel },
      ...(chatModels ?? []).map((mc) => ({
        value: mc.id,
        label: `${mc.modelName} · ${providerName(mc.provider)}`
      }))
    ];
    // Keep a saved id visible even when it isn't (or no longer is) in the project's list.
    if (current && !options.some((o) => o.value === current)) options.push({ value: current, label: current });
    return options;
  };
  // Errors on retrieval paths without an input of their own (the block, `queryTransform`, …).
  const otherErrors = Object.entries(errors).filter(
    ([path]) =>
      (path === 'retrieval' || path.startsWith('retrieval.')) &&
      (!INLINE_RETRIEVAL_PATHS.has(path) ||
        (!value.queryTransformEnabled && path.startsWith('retrieval.queryTransform.')))
  );
  const unitInput = (key: 'minRelevance' | 'weakHitThreshold', id: string, label: string) => (
    <div className='flex min-w-0 flex-col gap-1.5'>
      <label htmlFor={id} className='text-ink text-xs font-medium'>
        {label}
      </label>
      <InputNumber
        id={id}
        className='w-full'
        min={0}
        max={1}
        step={0.05}
        placeholder='Knowledge base setting'
        value={value[key]}
        status={errors[`retrieval.${key}`] ? 'error' : undefined}
        onChange={(v) => set({ [key]: typeof v === 'number' ? v : null })}
      />
      <FieldError message={errors[`retrieval.${key}`]} />
    </div>
  );

  return (
    <div className='border-border flex flex-col gap-3 border-t pt-4'>
      <div className='flex flex-col gap-0.5'>
        <span className='text-ink text-body font-medium'>Retrieval</span>
        <Hint>
          Overrides for the knowledge bases this agent searches. Empty fields inherit. Precedence: agent
          knowledge-base grant override &gt; agent runtime &gt; knowledge base.
        </Hint>
      </div>
      {otherErrors.map(([path, message]) => (
        <FieldError key={path} message={message} />
      ))}

      <div className='flex items-start gap-3'>
        <div className='flex min-w-0 flex-1 flex-col gap-0.5'>
          <span className='text-ink text-body font-medium'>Rewrite follow-up questions before searching</span>
          <Hint>
            Turns a follow-up like &ldquo;and on weekends?&rdquo; into a standalone search query using the recent
            conversation (one extra model call per search).
          </Hint>
        </div>
        <Switch
          checked={value.queryTransformEnabled}
          onChange={(checked) => set({ queryTransformEnabled: checked })}
          aria-label='Rewrite follow-up questions before searching'
        />
      </div>
      {value.queryTransformEnabled && (
        <div className='grid grid-cols-1 gap-3 sm:grid-cols-[minmax(0,1fr)_140px]'>
          <div className='flex min-w-0 flex-col gap-1.5'>
            <label htmlFor='agent-rt-qt-model' className='text-ink text-xs font-medium'>
              Rewrite model
            </label>
            <Select
              id='agent-rt-qt-model'
              value={value.queryTransformModelConfig}
              onChange={(v: string) => set({ queryTransformModelConfig: v })}
              options={modelOptions('Project utility model', value.queryTransformModelConfig)}
              status={errors['retrieval.queryTransform.modelConfig'] ? 'error' : undefined}
              showSearch
              optionFilterProp='label'
              className='w-full'
              suffixIcon={<Icons.chevronsUpDown size={18} className='text-ink-4' />}
            />
            <FieldError message={errors['retrieval.queryTransform.modelConfig']} />
          </div>
          <div className='flex min-w-0 flex-col gap-1.5'>
            <label htmlFor='agent-rt-qt-turns' className='text-ink text-xs font-medium'>
              History turns
            </label>
            <InputNumber
              id='agent-rt-qt-turns'
              className='w-full'
              min={1}
              max={20}
              step={1}
              precision={0}
              placeholder='3 (default)'
              value={value.queryTransformHistoryTurns}
              status={errors['retrieval.queryTransform.historyTurns'] ? 'error' : undefined}
              onChange={(v) => set({ queryTransformHistoryTurns: typeof v === 'number' ? v : null })}
            />
            <FieldError message={errors['retrieval.queryTransform.historyTurns']} />
          </div>
        </div>
      )}

      <div className='grid grid-cols-1 gap-3 sm:grid-cols-2'>
        {unitInput('minRelevance', 'agent-rt-min-relevance', 'Minimum relevance')}
        {unitInput('weakHitThreshold', 'agent-rt-weak-hit', 'Weak-match threshold')}
      </div>
      <div className='flex min-w-0 flex-col gap-1.5'>
        <label htmlFor='agent-rt-llm-rerank' className='text-ink text-xs font-medium'>
          LLM re-ranking model
        </label>
        <Select
          id='agent-rt-llm-rerank'
          value={value.llmRerankModelConfigId}
          onChange={(v: string) => set({ llmRerankModelConfigId: v })}
          options={modelOptions('Knowledge base setting', value.llmRerankModelConfigId)}
          status={errors['retrieval.llmRerankModelConfigId'] ? 'error' : undefined}
          showSearch
          optionFilterProp='label'
          className='w-full'
          suffixIcon={<Icons.chevronsUpDown size={18} className='text-ink-4' />}
        />
        <FieldError message={errors['retrieval.llmRerankModelConfigId']} />
      </div>
      <Hint>
        Minimum relevance (0–1) drops chunks scoring below it; a search whose best match scores below the weak-match
        threshold is flagged &ldquo;weak match&rdquo; in traces and transcripts.
      </Hint>
    </div>
  );
}

/**
 * The Runtime card: inheritance switches, skills (`runtime.skills`, see `RuntimeSkillsSection`) and direct-tool mode (`runtime.directTool`: one scripted tool
 * call with templated arguments, then a templated reply — no model, zero tokens). Controlled: the
 * agent form owns the state, validation and save. `errors` is keyed by the backend path without the
 * `runtime.` prefix (`directTool.tool`, `directTool.message.cases.0`, …; `''` = the whole block).
 */
export function RuntimeCard({
  envId,
  projectId,
  agentId,
  skillsHref,
  value,
  onChange,
  errors
}: {
  envId: string;
  /** for the retrieval model pickers (the project's chat models) */
  projectId: string;
  /** omitted on the create page (no grants yet: only the built-in handoff is offered) */
  agentId?: string;
  /** the environment's Skills page, linked from the skills picker */
  skillsHref: string;
  value: RuntimeFormState;
  onChange: (next: RuntimeFormState) => void;
  errors: Record<string, string>;
}) {
  const { data: grants } = useQuery({
    ...agentToolGrantsQueryOptions(envId, agentId ?? ''),
    enabled: !!agentId
  });
  const toolNames = directToolOptions((grants ?? []).map((g) => g.slug ?? ''), value.tool);
  const set = (patch: Partial<RuntimeFormState>) => onChange({ ...value, ...patch });
  // `runtime.routing` errors (only `hopCapFallbackMessage` today; any other routing path shows here too).
  const routingErrors = Object.entries(errors).filter(([path]) => path === 'routing' || path.startsWith('routing.'));

  const switchRow = (
    key: 'inheritSharedInstructions' | 'inheritGuardrails',
    title: string,
    body: string
  ) => (
    <div className='flex items-start gap-3'>
      <div className='flex min-w-0 flex-1 flex-col gap-0.5'>
        <span className='text-ink text-body font-medium'>{title}</span>
        <Hint>{body}</Hint>
      </div>
      <Switch checked={value[key]} onChange={(checked) => set({ [key]: checked })} aria-label={title} />
    </div>
  );

  return (
    <PanelCard
      title={
        <span className='inline-flex items-center gap-2 font-semibold'>
          <Icons.settings size={17} className='text-ink-4' />
          Runtime
        </span>
      }
      bodyClassName='flex flex-col gap-4 px-5 py-4'
    >
      <FieldError message={errors['']} />
      {switchRow(
        'inheritSharedInstructions',
        'Inherit shared instructions',
        'Off: ignore the shared instructions of the agents above this one (its own still apply).'
      )}
      {switchRow(
        'inheritGuardrails',
        'Inherit guardrails',
        'Off: ignore the guardrails of the agents above this one (its own still apply).'
      )}

      <RuntimeSkillsSection envId={envId} skillsHref={skillsHref} value={value} onChange={onChange} errors={errors} />

      <div className='border-border flex flex-col gap-3 border-t pt-4'>
        <div className='flex items-start gap-3'>
          <div className='flex min-w-0 flex-1 flex-col gap-0.5'>
            <span className='text-ink text-body font-medium'>Direct tool</span>
            <Hint>
              Skip the model: call one tool with fixed arguments, then send a fixed reply. Useful for a handoff
              agent. Transferred to, it answers once and the conversation goes back to its caller.
            </Hint>
          </div>
          <Switch
            checked={value.directToolEnabled}
            onChange={(checked) => set({ directToolEnabled: checked })}
            aria-label='Direct tool'
          />
        </div>

        {value.directToolEnabled && (
          <div className='flex flex-col gap-3'>
            <div className='flex flex-col gap-1.5'>
              <span className='text-ink text-xs font-medium'>Tool</span>
              <Select
                value={value.tool || undefined}
                onChange={(tool: string) => set({ tool })}
                placeholder='Choose a tool'
                status={errors['directTool.tool'] ? 'error' : undefined}
                options={toolNames.map((name) => ({
                  value: name,
                  label: name === HANDOFF_TOOL_NAME ? `${name} (built-in handoff)` : name
                }))}
                showSearch
                className='w-full'
              />
              <FieldError message={errors['directTool.tool']} />
              <Hint>
                {agentId
                  ? 'A granted tool, or the built-in handoff (it needs Human handoff enabled on this agent).'
                  : 'Grant tools after creating the agent; until then only the built-in handoff is available.'}
              </Hint>
            </div>

            <div className='flex flex-col gap-1.5'>
              <span className='text-ink text-xs font-medium'>Arguments</span>
              {value.args.map((row, i) => (
                <div key={i} className='flex flex-col gap-1'>
                  <div className='flex items-center gap-2'>
                    <Input
                      value={row.name}
                      onChange={(e) =>
                        set({ args: value.args.map((r, j) => (j === i ? { ...r, name: e.target.value } : r)) })
                      }
                      placeholder='name'
                      aria-label={`Argument ${i + 1} name`}
                      className='w-1/3 min-w-0 rounded-input font-mono text-xs'
                    />
                    <Input
                      value={row.value}
                      onChange={(e) =>
                        set({ args: value.args.map((r, j) => (j === i ? { ...r, value: e.target.value } : r)) })
                      }
                      placeholder='{{input.reason}}'
                      aria-label={`Argument ${i + 1} value`}
                      className='min-w-0 flex-1 rounded-input font-mono text-xs'
                    />
                    <Button
                      type='text'
                      size='small'
                      aria-label={`Remove argument ${i + 1}`}
                      icon={<Icons.close size={15} />}
                      onClick={() => set({ args: value.args.filter((_, j) => j !== i) })}
                    />
                  </div>
                  <FieldError message={errors[`directTool.arguments.${i}`]} />
                </div>
              ))}
              <Button
                size='small'
                icon={<Icons.add size={15} />}
                className='w-fit'
                onClick={() => set({ args: [...value.args, { name: '', value: '' }] })}
              >
                Add argument
              </Button>
              <FieldError message={errors['directTool.arguments']} />
              <Hint>
                Templates: <code className='font-mono'>{'{{input.message}}'}</code> (the user&apos;s message),{' '}
                <code className='font-mono'>{'{{input.reason}}'}</code> (the transfer reason),{' '}
                <code className='font-mono'>{'{{state.…}}'}</code>, <code className='font-mono'>{'{{vars.…}}'}</code>.
              </Hint>
            </div>

            <div className='flex flex-col gap-1.5'>
              <div className='flex flex-wrap items-center justify-between gap-2'>
                <span className='text-ink text-xs font-medium'>Reply</span>
                <Segmented<'text' | 'switch'>
                  size='small'
                  value={value.messageMode}
                  onChange={(messageMode) => set({ messageMode })}
                  options={[
                    { value: 'text', label: 'One message' },
                    { value: 'switch', label: 'Switch' }
                  ]}
                />
              </div>
              {value.messageMode === 'text' ? (
                <>
                  <TextArea
                    value={value.messageText}
                    onChange={(e) => set({ messageText: e.target.value })}
                    autoSize={{ minRows: 2, maxRows: 6 }}
                    placeholder='A colleague will take over shortly.'
                    status={errors['directTool.message'] ? 'error' : undefined}
                    aria-label='Reply'
                    className='rounded-input text-xs'
                  />
                  <FieldError message={errors['directTool.message']} />
                </>
              ) : (
                <div className='flex flex-col gap-2'>
                  <Input
                    value={value.select}
                    onChange={(e) => set({ select: e.target.value })}
                    placeholder='{{state.language}}'
                    addonBefore='Select'
                    status={errors['directTool.message.select'] ? 'error' : undefined}
                    aria-label='Select template'
                    className='font-mono text-xs'
                  />
                  <FieldError message={errors['directTool.message.select']} />
                  {value.cases.map((row, i) => (
                    <div key={i} className='flex flex-col gap-1'>
                      <div className='flex items-start gap-2'>
                        <Input
                          value={row.value}
                          onChange={(e) =>
                            set({ cases: value.cases.map((r, j) => (j === i ? { ...r, value: e.target.value } : r)) })
                          }
                          placeholder='de'
                          aria-label={`Case ${i + 1} value`}
                          className='w-1/4 min-w-0 rounded-input font-mono text-xs'
                        />
                        <TextArea
                          value={row.text}
                          onChange={(e) =>
                            set({ cases: value.cases.map((r, j) => (j === i ? { ...r, text: e.target.value } : r)) })
                          }
                          autoSize={{ minRows: 1, maxRows: 4 }}
                          placeholder='Reply for this case'
                          aria-label={`Case ${i + 1} reply`}
                          className='min-w-0 flex-1 rounded-input text-xs'
                        />
                        <Button
                          type='text'
                          size='small'
                          aria-label={`Remove case ${i + 1}`}
                          icon={<Icons.close size={15} />}
                          onClick={() => set({ cases: value.cases.filter((_, j) => j !== i) })}
                        />
                      </div>
                      <FieldError message={errors[`directTool.message.cases.${i}`]} />
                    </div>
                  ))}
                  <Button
                    size='small'
                    icon={<Icons.add size={15} />}
                    className='w-fit'
                    onClick={() => set({ cases: [...value.cases, { value: '', text: '' }] })}
                  >
                    Add case
                  </Button>
                  <FieldError message={errors['directTool.message.cases']} />
                  <TextArea
                    value={value.defaultText}
                    onChange={(e) => set({ defaultText: e.target.value })}
                    autoSize={{ minRows: 1, maxRows: 4 }}
                    placeholder='Default reply when no case matches'
                    status={errors['directTool.message.default'] ? 'error' : undefined}
                    aria-label='Default reply'
                    className='rounded-input text-xs'
                  />
                  <FieldError message={errors['directTool.message.default']} />
                </div>
              )}
              <Hint>
                The reply can also use <code className='font-mono'>{'{{input.toolResult}}'}</code> (the tool&apos;s output).
              </Hint>
            </div>
          </div>
        )}
      </div>

      <div className='border-border flex flex-col gap-1.5 border-t pt-4'>
        <label htmlFor='agent-rt-hop-cap-fallback' className='text-ink text-body font-medium'>
          Reply when the hop limit is reached
        </label>
        <Hint>Used when routing hits the hop limit and no agent produced any text. Empty = platform default.</Hint>
        <TextArea
          id='agent-rt-hop-cap-fallback'
          value={value.hopCapFallbackMessage}
          onChange={(e) => set({ hopCapFallbackMessage: e.target.value })}
          autoSize={{ minRows: 2, maxRows: 6 }}
          maxLength={HOP_CAP_FALLBACK_MAX}
          placeholder='Platform default'
          status={routingErrors.length > 0 ? 'error' : undefined}
          className='rounded-input text-xs'
        />
        {routingErrors.map(([path, message]) => (
          <FieldError key={path} message={message} />
        ))}
      </div>

      <RetrievalSection projectId={projectId} value={value} set={set} errors={errors} />
    </PanelCard>
  );
}
