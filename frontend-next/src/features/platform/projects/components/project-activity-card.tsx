'use client';

import { useMemo } from 'react';
import { useQueries, useQuery } from '@tanstack/react-query';
import { Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import Link from 'next/link';
import { auditLogQueryOptions } from '@/features/platform/audit-log/api/queries';
import { agentsQueryOptions } from '@/features/platform/agents/api/queries';
import { toolsQueryOptions } from '@/features/platform/tools/api/queries';
import { shortRelativeTime } from '../lib/relative-time';
import { OverviewCard } from './overview-card';
import type { AuditLogEntry, Environment } from '@/types/platform';

/**
 * Project overview "Activity" — the org audit log (`GET /orgs/{orgId}/audit-log`, last 200 rows) narrowed to
 * this project. The audit DTO carries no project/environment id (the DB row has them, the API
 * doesn't expose them), so rows are matched by `entityId` against this project's environments and
 * every agent/tool in them. That covers merges (entity = target env) and agent/tool commits/
 * deletes; rows about other entity types (variables, webhooks, KB sources…) can't be attributed to
 * a project from the API and are left out rather than guessed.
 */
export function ProjectActivityCard({ orgId, environments }: { orgId: string; environments: Environment[] }) {
  const audit = useQuery({ ...auditLogQueryOptions(orgId, 200), retry: false });
  const agentQs = useQueries({ queries: environments.map((e) => agentsQueryOptions(e.id)) });
  const toolQs = useQueries({ queries: environments.map((e) => toolsQueryOptions(e.id)) });

  const labelsKey = [...agentQs, ...toolQs].map((q) => q.dataUpdatedAt).join('|');
  const labels = useMemo(() => {
    const m = new Map<string, { label: string; env?: string }>();
    environments.forEach((e, i) => {
      m.set(e.id, { label: e.name });
      agentQs[i]?.data?.forEach((a) => m.set(a.id, { label: a.name, env: e.name }));
      toolQs[i]?.data?.forEach((t) => m.set(t.id, { label: t.slug, env: e.name }));
    });
    return m;
    // eslint-disable-next-line react-hooks/exhaustive-deps -- `labelsKey` is the stable proxy for the unstable useQueries arrays.
  }, [environments, labelsKey]);

  const rows = (audit.data ?? []).filter((r) => r.entityId && labels.has(r.entityId)).slice(0, 6);

  return (
    <OverviewCard
      title='Activity'
      action={
        <Link href={`/orgs/${orgId}/settings?tab=audit-log`} className='text-primary hover:text-primary-hover text-body'>
          Audit log
        </Link>
      }
    >
      {audit.isLoading ? (
        <div className='p-5'>
          <Skeleton active paragraph={{ rows: 3 }} title={false} />
        </div>
      ) : audit.isError ? (
        <div className='text-ink-4 px-5 py-6 text-body'>The audit log isn&apos;t available to you.</div>
      ) : rows.length === 0 ? (
        <div className='text-ink-4 px-5 py-6 text-body'>No recorded activity on this project yet.</div>
      ) : (
        <ul className='divide-surface-sunken divide-y'>
          {rows.map((r) => {
            const target = labels.get(r.entityId ?? '');
            const { icon: Icon, verb } = describe(r);
            return (
              <li key={r.id} className='flex items-center gap-3 px-5 py-3 text-body'>
                <Icon className='text-ink-4 h-[22px] w-[18px] shrink-0' />
                <span className='text-ink min-w-0 flex-1 truncate'>
                  <span>{actor(r)}</span> {verb}{' '}
                  <span className='text-ink font-medium'>{target?.label}</span>
                  {target?.env && <span className='text-ink-4'> on {target.env}</span>}
                </span>
                <span className='text-ink-5 shrink-0 text-xs'>{shortRelativeTime(r.occurredAt)}</span>
              </li>
            );
          })}
        </ul>
      )}
    </OverviewCard>
  );
}

function actor(r: AuditLogEntry): string {
  if (r.actorEmail) return r.actorEmail.split('@')[0];
  return r.actorType === 'USER' ? 'Someone' : r.actorType.charAt(0) + r.actorType.slice(1).toLowerCase();
}

function describe(r: AuditLogEntry): { icon: typeof Icons.merge; verb: string } {
  const a = r.action.toLowerCase();
  if (a === 'merge') return { icon: Icons.merge, verb: 'merged into' };
  if (a.endsWith('.deleted')) return { icon: Icons.trash, verb: 'deleted' };
  if (a.endsWith('.proposed_pr')) return { icon: Icons.pullRequest, verb: 'proposed a change to' };
  if (a.endsWith('.committed')) return { icon: Icons.commit, verb: 'updated' };
  if (a === 'create') return { icon: Icons.plusCircle, verb: 'created' };
  if (r.entityType === 'SubagentEdge') return { icon: Icons.hierarchy, verb: 'changed the subagents of' };
  if (r.entityType === 'AgentToolGrants') return { icon: Icons.tools, verb: 'changed tool access for' };
  if (r.entityType === 'AgentKnowledgeBaseLinks') return { icon: Icons.knowledgeBases, verb: 'changed knowledge for' };
  return { icon: Icons.activity, verb: a.replaceAll('.', ' ').replaceAll('_', ' ') };
}
