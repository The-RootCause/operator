'use client';

import Link from 'next/link';
import { Icons } from '@/components/icons';
import { ModelPicker } from '../model-picker';
import { RuntimeCard, SharedPromptsCard } from '../agent-runtime-card';
import { ReplyChecksCard } from '../agent-reply-checks-card';
import { fieldErrors } from './agent-form-constants';
import { VariableAutocompleteTextareaField } from './lazy-fields';
import type { AgentFormController } from './use-agent-form';

/** Shared prompts, Runtime and Reply checks — git-backed routing fields saved with the form. */
export function AgentRoutingCards({ ctx }: { ctx: AgentFormController }) {
  const {
    orgId,
    projectId,
    envId,
    agentId,
    isCreate,
    modelConfigs,
    sharedText,
    guardrailsText,
    setSharedText,
    setGuardrailsText,
    promptErrors,
    runtimeForm,
    setRuntimeForm,
    runtimeErrors,
    setRuntimeErrors,
    replyChecksForm,
    setReplyChecksForm,
    replyCheckErrors,
    setReplyCheckErrors
  } = ctx;
  return (
    <>
      <SharedPromptsCard
        sharedInstructions={sharedText}
        guardrails={guardrailsText}
        onSharedInstructionsChange={setSharedText}
        onGuardrailsChange={setGuardrailsText}
        errors={promptErrors}
      />
      <RuntimeCard
        envId={envId}
        projectId={projectId}
        agentId={isCreate ? undefined : agentId}
        skillsHref={`/orgs/${orgId}/projects/${projectId}/env/${envId}/skills`}
        value={runtimeForm}
        onChange={(next) => {
          setRuntimeForm(next);
          if (Object.keys(runtimeErrors).length > 0) setRuntimeErrors({});
        }}
        errors={runtimeErrors}
      />
      <ReplyChecksCard
        value={replyChecksForm}
        onChange={(next) => {
          setReplyChecksForm(next);
          if (Object.keys(replyCheckErrors).length > 0) setReplyCheckErrors({});
        }}
        errors={replyCheckErrors}
        modelConfigs={modelConfigs}
      />
    </>
  );
}

export function AgentModelField({ ctx, compact }: { ctx: AgentFormController; compact: boolean }) {
  const { form, modelConfigs, keyNameById, orgId, projectId } = ctx;
  return (
    <form.Field
      name='modelConfigId'
      children={(field) => {
        const errors = fieldErrors(field.state.meta.errors);
        return (
          <div className='flex flex-col gap-1.5'>
            <ModelPicker
              value={field.state.value}
              onChange={(id) => field.handleChange(id)}
              modelConfigs={modelConfigs}
              compact={compact}
              invalid={errors.length > 0}
              keyNameById={keyNameById}
            />
            {errors.map((e) => (
              <p key={e} className='text-danger-text text-xs'>
                {e}
              </p>
            ))}
            {modelConfigs.length === 0 && (
              <p className='text-warning-text flex items-center gap-1 text-xs'>
                <Icons.warning size={13} />
                <Link
                  href={`/orgs/${orgId}/projects/${projectId}/models/new`}
                  className='underline underline-offset-2'
                >
                  Add a chat model
                </Link>{' '}
                to this project first (embedding models can&apos;t run an agent).
              </p>
            )}
          </div>
        );
      }}
    />
  );
}

export function AgentInstructionsField({ ctx, rows }: { ctx: AgentFormController; rows: number }) {
  const { form, instructionsSuggestions } = ctx;
  return (
    <form.AppField
      name='instructionsText'
      children={(field) => (
        <VariableAutocompleteTextareaField
          field={field}
          rows={rows}
          language='markdown'
          borderless
          lineNumbers
          suggestions={instructionsSuggestions}
          placeholder='You are… (type {{ to insert a variable)'
        />
      )}
    />
  );
}
