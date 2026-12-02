'use client';

import { Icons } from '@/components/icons';
import { VariableReferenceHelper } from '@/features/platform/tools/components/variable-reference-helper';
import { ToolsPanel } from '../tools-panel';
import { AgentSkillsCard } from '@/features/platform/skills/components/agent-skills-card';
import { KbAccessSection } from '../kb-access-section';
import { SubagentsPanel } from '../subagents-panel';
import { AgentHandoffPanel } from '@/features/platform/handoff/components/agent-handoff-panel';
import { PanelCard, TextLink } from '../list-primitives';
import type { Agent } from '@/types/platform';
import { AgentInstructionsField, AgentModelField, AgentRoutingCards } from './agent-form-fields';
import type { AgentFormController } from './use-agent-form';

/** Agent editor left column: Details, Model, Instructions and the routing cards — the git-backed form. */
export function AgentEditMainColumn({ ctx }: { ctx: AgentFormController }) {
  const { form, envLoaded, isMainAgent, setModelSettingsOpen, modelConfigId, envId } = ctx;
  return (
    <form
      className='flex min-w-0 flex-col gap-4'
      onSubmit={(e) => {
        e.preventDefault();
        form.handleSubmit();
      }}
    >
      {/* Name/description. The main agent can't be renamed, but its description is a real,
          stored field that a gitless merge can conflict on — so it stays editable here
          (hiding it left a description conflict unresolvable from the UI). */}
      {envLoaded && (
        <PanelCard title='Details' bodyClassName='grid grid-cols-1 gap-4 md:grid-cols-2'>
          <form.AppField
            name='name'
            children={(field) =>
              isMainAgent ? (
                <field.TextField
                  label='Name'
                  required
                  disabled
                  description="The main agent can't be renamed."
                />
              ) : (
                <field.TextField label='Name' required placeholder='Support Bot' />
              )
            }
          />
          <form.AppField
            name='description'
            children={(field) => (
              <field.TextField
                label='Description'
                placeholder='Optional'
                description='Shown in lists — not sent to the model.'
              />
            )}
          />
        </PanelCard>
      )}

      <PanelCard
        inlineHeader
        title='Model'
        action={
          <TextLink onClick={() => setModelSettingsOpen(true)} disabled={!modelConfigId}>
            Customize settings
          </TextLink>
        }
      >
        <AgentModelField ctx={ctx} compact={false} />
      </PanelCard>

      <PanelCard
        title='Instructions'
        action={
          <span className='text-ink-4 text-xs'>
            <VariableReferenceHelper
              envId={envId}
              inputNames={[]}
              showInput={false}
              variant='link'
            />
          </span>
        }
        flush
        className='min-h-[440px] flex-1'
      >
        <div className='px-2 py-3'>
          <AgentInstructionsField ctx={ctx} rows={18} />
        </div>
      </PanelCard>

      <AgentRoutingCards ctx={ctx} />
    </form>
  );
}

/**
 * Right column — tool access, knowledge-base access and subagents. Each panel renders its own card
 * and writes on change: the relations are part of agent.yaml, so each change is its own commit (or,
 * on a protected branch, its own pull request that applies on merge), separate from the Save below.
 * The note says so up front and every panel toasts.
 */
export function AgentEditSideColumn({ ctx, agent }: { ctx: AgentFormController; agent: Agent }) {
  const { isCreate, isPullRequestMode, branchName, envId, agentId, orgId, projectId, isSubagent } =
    ctx;
  return (
    <div className='flex min-w-0 flex-col gap-4'>
      {!isCreate && agent?.pendingPrUrl && (
        // A proposed change isn't served until its pull request merges (the fields here are
        // what runs now); link to it so the reviewer can find it.
        <p className='text-ink-3 flex items-start gap-1.5 text-xs leading-normal'>
          <Icons.info size={14} className='mt-px shrink-0' />
          <span>
            A change to this agent is waiting in a{' '}
            <a
              href={agent.pendingPrUrl}
              target='_blank'
              rel='noreferrer'
              className='text-brand underline'
            >
              pull request
            </a>
            . What you see here is what runs until it is merged.
          </span>
        </p>
      )}
      <p className='text-ink-4 flex items-start gap-1.5 text-xs leading-normal'>
        <Icons.info size={14} className='mt-px shrink-0' />
        <span>
          Tools, knowledge and subagents save as soon as you change them
          {isPullRequestMode
            ? ` — each change opens its own pull request on ${branchName} and applies once it is merged.`
            : '.'}{' '}
          Details, model, instructions, shared prompts and runtime wait for Save.
        </span>
      </p>
      <ToolsPanel envId={envId} agentId={agentId} />
      <KbAccessSection orgId={orgId} projectId={projectId} envId={envId} agentId={agentId} />
      <AgentSkillsCard
        envId={envId}
        agentId={agentId}
        envBase={`/orgs/${orgId}/projects/${projectId}/env/${envId}`}
      />
      <SubagentsPanel
        orgId={orgId}
        projectId={projectId}
        envId={envId}
        agentId={agentId}
        agentName={agent.name}
      />
      {!isSubagent && (
        <AgentHandoffPanel orgId={orgId} projectId={projectId} envId={envId} agentId={agentId} />
      )}
    </div>
  );
}
