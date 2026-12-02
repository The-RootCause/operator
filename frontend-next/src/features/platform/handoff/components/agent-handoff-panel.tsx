'use client';

import { useQuery } from '@tanstack/react-query';
import Link from 'next/link';
import { Switch } from 'antd';
import { toast } from 'sonner';
import { Icons } from '@/components/icons';
import { PanelCard } from '@/features/platform/agents/components/list-primitives';
import { getErrorMessage } from '@/lib/platform-api/errors';
import { useUpdateAgentHandoffSettings } from '../api/mutations';
import { agentHandoffSettingsQueryOptions } from '../api/queries';

/**
 * Agent editor's "Allow human handoff" toggle (`GET/PUT /api/v1/environments/{envId}/agents/{agentId}/handoff-settings`).
 * When on, the agent's top-level turns get the built-in `request_human_handoff(reason, summary)` tool —
 * only offered while the project has an enabled handoff integration. Postgres-only like tool grants:
 * saves immediately, not part of agent.yaml / Save.
 */
export function AgentHandoffPanel({
  orgId,
  projectId,
  envId,
  agentId
}: {
  orgId: string;
  projectId: string;
  envId: string;
  agentId: string;
}) {
  const { data, isLoading } = useQuery(agentHandoffSettingsQueryOptions(envId, agentId));
  const update = useUpdateAgentHandoffSettings(envId, agentId);

  return (
    <PanelCard
      inlineHeader
      title='Human handoff'
      action={
        <Switch
          size='small'
          aria-label='Allow human handoff'
          checked={data?.allowHumanHandoff ?? false}
          loading={isLoading || update.isPending}
          onChange={(checked) =>
            update.mutate(checked, {
              onSuccess: () => toast.success(checked ? 'Human handoff allowed' : 'Human handoff turned off'),
              onError: (e) => toast.error(getErrorMessage(e, "Couldn't update the setting."))
            })
          }
        />
      }
    >
      <div className='text-ink-3 flex flex-col gap-2 text-body'>
        <span>
          Allow the agent to call <span className='font-mono text-meta'>request_human_handoff</span> to pass the
          conversation to a human agent. The AI stays paused until the human ends the handoff.
        </span>
        {data && !data.integrationEnabled && (
          <span className='text-warning-text flex items-start gap-1.5 text-xs'>
            <Icons.warning size={14} className='mt-px shrink-0' />
            <span>
              No handoff integration is enabled for this project, so the tool isn&apos;t offered yet.{' '}
              <Link href={`/orgs/${orgId}/projects/${projectId}/integrations`} className='text-primary hover:text-primary-hover'>
                Set one up
              </Link>
            </span>
          </span>
        )}
      </div>
    </PanelCard>
  );
}
