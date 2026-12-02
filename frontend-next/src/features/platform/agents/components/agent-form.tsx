'use client';

import { ModelConfigSettingsModal } from '@/features/platform/model-configs/components/model-config-settings-modal';
import type { Agent, LlmModelConfig } from '@/types/platform';
import { useAgentForm } from './agent-form/use-agent-form';
import { AgentCreateView } from './agent-form/agent-create-view';
import { AgentEditHeader } from './agent-form/agent-edit-header';
import { AgentEditMainColumn, AgentEditSideColumn } from './agent-form/agent-edit-columns';
import { AgentSaveBar } from './agent-form/agent-save-bar';
import {
  AgentChatModal,
  AgentStaleSaveDialog,
  DeleteAgentDialog
} from './agent-form/agent-dialogs';

/**
 * The agent editor and the create-agent page, one component split on
 * `agent === null`. Full page rather than a Modal: model picker fed by a live query, a full-height
 * instructions editor, and a real optimistic-concurrency (stale-base) conflict flow with its own
 * dialog. `agentId === 'new'` reuses the same `[agentId]` route.
 *
 * 2026-11 redesign layout (edit): header with the agent's name + "Main agent"/"Subagent of X" pill +
 * sync status, the agent's YAML `filePath` in mono, and Conversations / Test in chat / Remove
 * actions; a two-column body — left: Model card (the `ModelPicker` row with the config's real param
 * chips, "Customize settings" → `ModelConfigSettingsModal`) and an Instructions card (borderless
 * CodeMirror with `{{`-autocomplete, "Insert variable" popover in the header); for non-main agents a
 * Details card (name/description) sits above them. Right: Tools, Knowledge and Subagents cards (each
 * persists immediately — they're plain Postgres CRUD, not git-backed). The git-backed fields (name/
 * description/instructions/model) are saved from the dark `StickyBar`, which only appears once the
 * form differs from the loaded agent, lists what changed, and states the environment's real write
 * mode (`DIRECT` → commit to the branch, `PULL_REQUEST` → opens a pull request).
 *
 * Create: centered column, three template cards that prefill instructions, one card with
 * name + model / description / instructions, and a Cancel / Create footer. Tools, knowledge and
 * subagents are granted after creation (they need a real agent id).
 *
 * Split across `./agent-form/`: `use-agent-form.ts` holds every hook (state, queries, mutations,
 * the TanStack form) in its original order; the sibling files are the rendered sections.
 */
export function AgentForm({
  orgId,
  projectId,
  envId,
  agentId,
  agent,
  modelConfigs
}: {
  orgId: string;
  projectId: string;
  envId: string;
  agentId: string;
  agent: Agent | null;
  modelConfigs: LlmModelConfig[];
}) {
  const isCreate = agent === null;
  const ctx = useAgentForm({ orgId, projectId, envId, agentId, agent, modelConfigs });
  const { isSubagent, isDirty, modelConfigId, modelSettingsOpen, setModelSettingsOpen } = ctx;

  // --------------------------------------------------------------------------------------- create
  if (isCreate) {
    return <AgentCreateView ctx={ctx} />;
  }

  // ----------------------------------------------------------------------------------------- edit
  return (
    // Fills the viewport like the design's canvas: content area minus the shell's top bar and
    // PageContainer's vertical padding, with 64px kept free under the cards for the sticky save bar
    // (design: 96px bottom padding = 64 + PageContainer's 32).
    <div className='flex min-h-[calc(100dvh-var(--topbar-height)-var(--content-pt)-var(--content-pb))] flex-col gap-5 pb-16'>
      <AgentEditHeader ctx={ctx} agent={agent} />

      <div className='grid flex-1 grid-cols-1 gap-5 xl:grid-cols-[minmax(0,1fr)_420px]'>
        <AgentEditMainColumn ctx={ctx} />
        <AgentEditSideColumn ctx={ctx} agent={agent} />
      </div>

      {isDirty && <AgentSaveBar ctx={ctx} />}

      {modelConfigId && (
        <ModelConfigSettingsModal
          projectId={projectId}
          modelConfigId={modelConfigId}
          open={modelSettingsOpen}
          onOpenChange={setModelSettingsOpen}
        />
      )}

      <AgentStaleSaveDialog ctx={ctx} />

      {!isCreate && <DeleteAgentDialog ctx={ctx} agent={agent} />}

      {!isCreate && !isSubagent && <AgentChatModal ctx={ctx} agent={agent} />}
    </div>
  );
}
