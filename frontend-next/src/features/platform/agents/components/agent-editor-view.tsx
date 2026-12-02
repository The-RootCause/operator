'use client';

import { useSuspenseQuery } from '@tanstack/react-query';
import { agentModelOptionsQueryOptions, agentQueryOptions } from '../api/queries';
import { AgentForm } from './agent-form';
import type { Agent } from '@/types/platform';

interface Props {
  orgId: string;
  projectId: string;
  envId: string;
  agentId: string;
}

/**
 * Splits create vs. edit into separate branches (rather than one component conditionally calling
 * `agentQueryOptions`) so the `agentId === 'new'` case never calls a suspense query for an agent
 * that doesn't exist — mirrors `../../products/components/product-view-page.tsx`'s
 * `ProductViewPage`/`EditProductView` split for the same reason.
 */
export function AgentEditorView({ orgId, projectId, envId, agentId }: Props) {
  if (agentId === 'new') {
    return <ModelConfigsLoader orgId={orgId} projectId={projectId} envId={envId} agentId={agentId} agent={null} />;
  }
  return <EditAgentLoader orgId={orgId} projectId={projectId} envId={envId} agentId={agentId} />;
}

function EditAgentLoader({ orgId, projectId, envId, agentId }: Props) {
  const { data: agent } = useSuspenseQuery(agentQueryOptions(envId, agentId));
  return <ModelConfigsLoader orgId={orgId} projectId={projectId} envId={envId} agentId={agentId} agent={agent} />;
}

function ModelConfigsLoader({ orgId, projectId, envId, agentId, agent }: Props & { agent: Agent | null }) {
  // Chat-capable configs only — embedding models can't drive an agent.
  const { data: modelConfigs } = useSuspenseQuery(agentModelOptionsQueryOptions(projectId));
  return (
    <AgentForm
      orgId={orgId}
      projectId={projectId}
      envId={envId}
      agentId={agentId}
      agent={agent}
      modelConfigs={modelConfigs}
    />
  );
}
