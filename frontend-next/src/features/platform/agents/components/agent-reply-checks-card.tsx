'use client';

import { Button, Input, InputNumber, Select, Switch } from 'antd';
import { Icons } from '@/components/icons';
import type { LlmModelConfig } from '@/types/platform';
import {
  GUARDRAILS_PATH,
  MAX_INSTRUCTION_LENGTH,
  MAX_PATTERNS,
  MAX_SENTENCES_MAX,
  MAX_SENTENCES_MIN,
  hasAnyCheck,
  type ReplyChecksFormState
} from '../lib/reply-checks';
import { providerLabel } from './model-picker';
import { PanelCard } from './list-primitives';

const { TextArea } = Input;
const P = GUARDRAILS_PATH;

function FieldError({ message }: { message?: string }) {
  if (!message) return null;
  return <p className='text-danger-text text-xs'>{message}</p>;
}

function Hint({ children }: { children: React.ReactNode }) {
  return <p className='text-ink-4 text-xs leading-normal'>{children}</p>;
}

function SwitchRow({
  title,
  body,
  checked,
  onChange
}: {
  title: string;
  body: React.ReactNode;
  checked: boolean;
  onChange: (checked: boolean) => void;
}) {
  return (
    <div className='flex items-start gap-3'>
      <div className='flex min-w-0 flex-1 flex-col gap-0.5'>
        <span className='text-ink text-body font-medium'>{title}</span>
        <Hint>{body}</Hint>
      </div>
      <Switch checked={checked} onChange={onChange} aria-label={title} />
    </div>
  );
}

/** Errors the card renders next to a specific input; anything else is shown at the top. */
const FIELD_ERROR = new RegExp(
  `^${P.replace('.', '\\.')}\\.(maxSentences|languageMatch\\.stateKey|(forbiddenPatterns|requiredPatterns)(\\[\\d+\\])?|ordering(\\[\\d+\\]\\.(pattern|notBefore))?|grounding\\.modelConfigId|reprompt\\.(maxAttempts|instruction))$`
);

function PatternList({
  label,
  hint,
  field,
  patterns,
  placeholder,
  errors,
  onChange
}: {
  label: string;
  hint: string;
  field: 'forbiddenPatterns' | 'requiredPatterns';
  patterns: string[];
  placeholder: string;
  errors: Record<string, string>;
  onChange: (next: string[]) => void;
}) {
  const path = `${P}.${field}`;
  return (
    <div className='flex flex-col gap-1.5'>
      <span className='text-ink text-xs font-medium'>{label}</span>
      <Hint>{hint}</Hint>
      {patterns.map((pattern, i) => (
        <div key={i} className='flex flex-col gap-1'>
          <div className='flex items-center gap-2'>
            <Input
              value={pattern}
              onChange={(e) => onChange(patterns.map((p, j) => (j === i ? e.target.value : p)))}
              placeholder={placeholder}
              status={errors[`${path}[${i}]`] ? 'error' : undefined}
              aria-label={`${label} ${i + 1}`}
              className='min-w-0 flex-1 rounded-input font-mono text-xs'
            />
            <Button
              type='text'
              size='small'
              aria-label={`Remove ${label.toLowerCase()} ${i + 1}`}
              icon={<Icons.close size={15} />}
              onClick={() => onChange(patterns.filter((_, j) => j !== i))}
            />
          </div>
          <FieldError message={errors[`${path}[${i}]`]} />
        </div>
      ))}
      <Button
        size='small'
        icon={<Icons.add size={15} />}
        className='w-fit'
        disabled={patterns.length >= MAX_PATTERNS}
        onClick={() => onChange([...patterns, ''])}
      >
        Add pattern
      </Button>
      <FieldError message={errors[path]} />
    </div>
  );
}

/**
 * The "Reply checks" card (`runtime.guardrails`): opt-in checks on the final reply of each turn, with
 * a corrective re-prompt on failure. Controlled: the agent form owns the state, validation and save.
 * `errors` is keyed by the backend's full path (`runtime.guardrails.forbiddenPatterns[1]`, …).
 */
export function ReplyChecksCard({
  value,
  onChange,
  errors,
  modelConfigs
}: {
  value: ReplyChecksFormState;
  onChange: (next: ReplyChecksFormState) => void;
  errors: Record<string, string>;
  /** the project's chat model configs (grounding verifier) */
  modelConfigs: LlmModelConfig[];
}) {
  const set = (patch: Partial<ReplyChecksFormState>) => onChange({ ...value, ...patch });
  const otherErrors = Object.entries(errors)
    .filter(([key]) => !FIELD_ERROR.test(key))
    .map(([, message]) => message);
  const verifierOptions = [
    { value: '', label: 'Automatic (project utility model)' },
    ...modelConfigs.map((m) => ({
      value: m.id,
      label: `${m.modelName} · ${providerLabel(m.provider)}`
    }))
  ];
  // A verifier config that's no longer listed still shows (by id) rather than silently reading "Automatic".
  if (
    value.groundingModelConfigId &&
    !modelConfigs.some((m) => m.id === value.groundingModelConfigId)
  ) {
    verifierOptions.push({
      value: value.groundingModelConfigId,
      label: value.groundingModelConfigId
    });
  }

  return (
    <PanelCard
      title={
        <span className='inline-flex items-center gap-2 font-semibold'>
          <Icons.rule size={17} className='text-ink-4' />
          Reply checks
        </span>
      }
      bodyClassName='flex flex-col gap-4 px-5 py-4'
    >
      {otherErrors.map((message, i) => (
        <FieldError key={i} message={message} />
      ))}
      <SwitchRow
        title='Check replies before they are sent'
        body={
          <>
            Opt-in checks on the final reply of each turn. A failed check triggers a corrective
            re-prompt (once by default). Checks fail open: one that errors never blocks the reply.
          </>
        }
        checked={value.enabled}
        onChange={(enabled) => set({ enabled })}
      />

      {value.enabled && (
        <>
          {!hasAnyCheck(value) && (
            <p className='bg-warning-soft text-warning-text border-warning-border rounded-input border px-3 py-2 text-xs'>
              No check is set yet, so nothing runs. Turn on at least one below.
            </p>
          )}

          <div className='border-border flex flex-col gap-1.5 border-t pt-4'>
            <label htmlFor='reply-checks-max-sentences' className='text-ink text-xs font-medium'>
              Max sentences
            </label>
            <InputNumber<number>
              id='reply-checks-max-sentences'
              min={MAX_SENTENCES_MIN}
              max={MAX_SENTENCES_MAX}
              precision={0}
              value={value.maxSentences}
              onChange={(n) => set({ maxSentences: typeof n === 'number' ? n : null })}
              placeholder='No limit'
              status={errors[`${P}.maxSentences`] ? 'error' : undefined}
              className='w-full max-w-40'
            />
            <FieldError message={errors[`${P}.maxSentences`]} />
          </div>

          <div className='flex flex-col gap-2'>
            <SwitchRow
              title="Match the customer's language"
              body='The reply must be in the language the customer wrote in.'
              checked={value.languageMatch}
              onChange={(languageMatch) => set({ languageMatch })}
            />
            {value.languageMatch && (
              <div className='flex flex-col gap-1.5'>
                <label htmlFor='reply-checks-language-key' className='text-ink text-xs font-medium'>
                  Fallback language state key
                </label>
                <Input
                  id='reply-checks-language-key'
                  value={value.languageStateKey}
                  onChange={(e) => set({ languageStateKey: e.target.value })}
                  placeholder='language'
                  status={errors[`${P}.languageMatch.stateKey`] ? 'error' : undefined}
                  className='rounded-input font-mono text-xs'
                />
                <FieldError message={errors[`${P}.languageMatch.stateKey`]} />
                <Hint>
                  Optional. Used only when the customer&apos;s message is too short to tell its
                  language.
                </Hint>
              </div>
            )}
          </div>

          <SwitchRow
            title='Flag tool narration'
            body="Replies like 'I will now call the search tool'."
            checked={value.toolNarration}
            onChange={(toolNarration) => set({ toolNarration })}
          />

          <div className='border-border flex flex-col gap-4 border-t pt-4'>
            <Hint>Patterns are regular expressions, matched case-insensitively.</Hint>
            <PatternList
              label='Forbidden patterns'
              hint='The reply must not match any of these.'
              field='forbiddenPatterns'
              patterns={value.forbiddenPatterns}
              placeholder='as an ai'
              errors={errors}
              onChange={(forbiddenPatterns) => set({ forbiddenPatterns })}
            />
            <PatternList
              label='Required patterns'
              hint='The reply must match every one of these.'
              field='requiredPatterns'
              patterns={value.requiredPatterns}
              placeholder='thank'
              errors={errors}
              onChange={(requiredPatterns) => set({ requiredPatterns })}
            />

            <div className='flex flex-col gap-1.5'>
              <span className='text-ink text-xs font-medium'>Ordering rules</span>
              <Hint>Pattern A must not appear before pattern B.</Hint>
              {value.ordering.map((rule, i) => {
                const patternError = errors[`${P}.ordering[${i}].pattern`];
                const notBeforeError = errors[`${P}.ordering[${i}].notBefore`];
                const update = (patch: Partial<typeof rule>) =>
                  set({
                    ordering: value.ordering.map((r, j) => (j === i ? { ...r, ...patch } : r))
                  });
                return (
                  <div key={i} className='flex flex-col gap-1'>
                    <div className='flex items-start gap-2'>
                      <div className='flex min-w-0 flex-1 flex-col gap-2 sm:flex-row sm:items-center'>
                        <Input
                          value={rule.pattern}
                          onChange={(e) => update({ pattern: e.target.value })}
                          placeholder='goodbye'
                          addonBefore='A'
                          status={patternError ? 'error' : undefined}
                          aria-label={`Ordering rule ${i + 1} pattern`}
                          className='min-w-0 flex-1 font-mono text-xs'
                        />
                        <span className='text-ink-4 shrink-0 text-xs'>not before</span>
                        <Input
                          value={rule.notBefore}
                          onChange={(e) => update({ notBefore: e.target.value })}
                          placeholder='order number'
                          addonBefore='B'
                          status={notBeforeError ? 'error' : undefined}
                          aria-label={`Ordering rule ${i + 1} must not appear before`}
                          className='min-w-0 flex-1 font-mono text-xs'
                        />
                      </div>
                      <Button
                        type='text'
                        size='small'
                        aria-label={`Remove ordering rule ${i + 1}`}
                        icon={<Icons.close size={15} />}
                        onClick={() => set({ ordering: value.ordering.filter((_, j) => j !== i) })}
                      />
                    </div>
                    <FieldError message={patternError && `A: ${patternError}`} />
                    <FieldError message={notBeforeError && `B: ${notBeforeError}`} />
                  </div>
                );
              })}
              <Button
                size='small'
                icon={<Icons.add size={15} />}
                className='w-fit'
                disabled={value.ordering.length >= MAX_PATTERNS}
                onClick={() =>
                  set({ ordering: [...value.ordering, { pattern: '', notBefore: '' }] })
                }
              >
                Add rule
              </Button>
              <FieldError message={errors[`${P}.ordering`]} />
            </div>
          </div>

          <div className='border-border flex flex-col gap-2 border-t pt-4'>
            <SwitchRow
              title='Grounding check'
              body='A verifier model checks that the reply is supported by the tool results and knowledge retrieved this turn.'
              checked={value.grounding}
              onChange={(grounding) => set({ grounding })}
            />
            {value.grounding && (
              <div className='flex flex-col gap-1.5'>
                <span className='text-ink text-xs font-medium'>Verifier model</span>
                <Select
                  value={value.groundingModelConfigId}
                  onChange={(groundingModelConfigId: string) => set({ groundingModelConfigId })}
                  options={verifierOptions}
                  aria-label='Verifier model'
                  showSearch
                  optionFilterProp='label'
                  className='w-full'
                />
                <FieldError message={errors[`${P}.grounding.modelConfigId`]} />
              </div>
            )}
          </div>

          <div className='border-border flex flex-col gap-3 border-t pt-4'>
            <div className='flex flex-col gap-1.5'>
              <span className='text-ink text-xs font-medium'>Corrective attempts</span>
              <Select<number>
                value={value.maxAttempts}
                onChange={(maxAttempts) => set({ maxAttempts })}
                status={errors[`${P}.reprompt.maxAttempts`] ? 'error' : undefined}
                aria-label='Corrective attempts'
                options={[
                  { value: 0, label: '0 · observe only' },
                  { value: 1, label: '1 (default)' },
                  { value: 2, label: '2' }
                ]}
                className='w-full max-w-60'
              />
              <FieldError message={errors[`${P}.reprompt.maxAttempts`]} />
              <Hint>
                {value.maxAttempts === 0
                  ? 'Violations are recorded on the conversation; replies are never changed.'
                  : 'On a failed check the model is asked to fix its reply. If it still fails, the best attempt is sent.'}
              </Hint>
            </div>
            {value.maxAttempts > 0 && (
              <div className='flex flex-col gap-1.5'>
                <label htmlFor='reply-checks-instruction' className='text-ink text-xs font-medium'>
                  Extra corrective instruction
                </label>
                <TextArea
                  id='reply-checks-instruction'
                  value={value.instruction}
                  onChange={(e) => set({ instruction: e.target.value })}
                  autoSize={{ minRows: 2, maxRows: 6 }}
                  maxLength={MAX_INSTRUCTION_LENGTH}
                  placeholder='Answer in {{language}}.'
                  status={errors[`${P}.reprompt.instruction`] ? 'error' : undefined}
                  className='rounded-input text-xs'
                />
                <FieldError message={errors[`${P}.reprompt.instruction`]} />
                <Hint>
                  Optional, added to the re-prompt. Can use{' '}
                  <code className='font-mono'>{'{{language}}'}</code>.
                </Hint>
              </div>
            )}
          </div>
        </>
      )}
    </PanelCard>
  );
}
