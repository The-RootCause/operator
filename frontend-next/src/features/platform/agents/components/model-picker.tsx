'use client';

import { Dropdown } from 'antd';
import { Icons } from '@/components/icons';
import { brandTitle } from '@/components/icons/brands';
import { ModelIcon } from '@/components/icons/model-icon';
import { cn } from '@/lib/utils';
import type { LlmModelConfig } from '@/types/platform';

const PROVIDER_LABEL: Record<string, string> = {
  OPENAI: 'OpenAI',
  ANTHROPIC: 'Anthropic',
  AZURE_OPENAI: 'Azure OpenAI',
  BEDROCK: 'Bedrock',
  OLLAMA: 'Ollama',
  OPENAI_COMPATIBLE: 'OpenAI-compatible'
};

/** Menu key of the "no model of its own" choice; the form value for it is `''`. */
const PROJECT_DEFAULT_KEY = '__project_default__';
/** An agent without a model runs on the project's default chat model (and a new one is given it). */
export const PROJECT_DEFAULT_LABEL = 'Project default model';

export function providerLabel(provider: string) {
  return PROVIDER_LABEL[provider] ?? brandTitle(provider);
}

/** Real params of a model config rendered as the design's small mono chips ("temp 0.7", "1,024 tok", "3 retries"). */
function paramChips(config: LlmModelConfig): string[] {
  const chips: string[] = [];
  const p = config.params ?? {};
  if (typeof p.temperature === 'number') chips.push(`temp ${p.temperature}`);
  if (typeof p.maxTokens === 'number') chips.push(`${p.maxTokens.toLocaleString()} tok`);
  if (typeof config.maxRetries === 'number' && config.maxRetries > 0) {
    chips.push(`${config.maxRetries} ${config.maxRetries === 1 ? 'retry' : 'retries'}`);
  }
  return chips;
}

/**
 * The agent's model selector as the design's "selected model row" (editor Model card / New agent Model field):
 * model-family logo tile, model name, provider line, the config's real param chips, and an up/down
 * chevron — the whole row is a click target opening a menu of this project's model configs. Same
 * value contract as the `SelectField` it replaced (a `LlmModelConfig.id`, or `''` for none = the
 * project's default chat model, which the menu offers as its first item once a model is picked).
 */
export function ModelPicker({
  value,
  onChange,
  modelConfigs,
  compact = false,
  invalid = false,
  keyNameById
}: {
  value: string;
  onChange: (id: string) => void;
  modelConfigs: LlmModelConfig[];
  /** 40px form-field height (New agent) instead of the 46px card row (agent editor). */
  compact?: boolean;
  invalid?: boolean;
  /** Org API-key names by id — renders the row's `OpenAI · key "Production"` subline. */
  keyNameById?: Map<string, string>;
}) {
  const selected = modelConfigs.find((m) => m.id === value);
  const chips = selected && !compact ? paramChips(selected) : [];
  const keyName = selected?.apiKeyId ? keyNameById?.get(selected.apiKeyId) : undefined;

  return (
    <Dropdown
      trigger={['click']}
      disabled={modelConfigs.length === 0}
      menu={{
        selectable: true,
        selectedKeys: value ? [value] : [],
        onClick: ({ key }) => onChange(key === PROJECT_DEFAULT_KEY ? '' : key),
        items: [
          ...(value
            ? [
                {
                  key: PROJECT_DEFAULT_KEY,
                  label: <span className='text-ink-3'>{PROJECT_DEFAULT_LABEL}</span>
                },
                { type: 'divider' as const }
              ]
            : []),
          ...modelConfigs.map((m) => ({
            key: m.id,
            label: (
              <span className='flex items-center gap-2'>
                <ModelIcon model={m.modelName} provider={m.provider} size={20} />
                <span className='text-ink'>{m.modelName}</span>
                <span className='text-ink-4 text-xs'>{providerLabel(m.provider)}</span>
              </span>
            )
          }))
        ]
      }}
    >
      <button
        type='button'
        className={cn(
          'border-border-strong bg-card hover:border-primary-border focus-visible:ring-focus-ring flex w-full items-center rounded-input border text-left text-sm transition-colors outline-none focus-visible:ring-[3px]',
          compact ? 'h-10 gap-2.5 px-2.5' : 'h-[46px] gap-3 px-3',
          invalid && 'border-danger-border'
        )}
      >
        {selected ? (
          <>
            <ModelIcon
              model={selected.modelName}
              provider={selected.provider}
              size={compact ? 22 : 26}
            />
            {compact ? (
              <span className='text-ink min-w-0 flex-1 truncate'>
                {selected.modelName}{' '}
                <span className='text-ink-4 text-meta'>· {providerLabel(selected.provider)}</span>
              </span>
            ) : (
              <span className='flex min-w-0 flex-1 flex-col gap-px'>
                <span className='text-ink truncate font-medium'>{selected.modelName}</span>
                <span className='text-ink-4 truncate text-xs'>
                  {providerLabel(selected.provider)}
                  {keyName && ` · key "${keyName}"`}
                </span>
              </span>
            )}
            {chips.length > 0 && (
              <span className='text-ink-2 flex gap-1.5 font-mono text-caption'>
                {chips.map((c) => (
                  <span key={c} className='bg-surface-sunken rounded-tag px-1.5 py-0.5'>
                    {c}
                  </span>
                ))}
              </span>
            )}
          </>
        ) : (
          <span className='text-ink-5 flex-1 text-body'>
            {modelConfigs.length === 0
              ? 'No models configured in this project yet'
              : PROJECT_DEFAULT_LABEL}
          </span>
        )}
        <Icons.chevronsUpDown size={18} className='text-ink-4 shrink-0' />
      </button>
    </Dropdown>
  );
}
