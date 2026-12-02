'use client';

import { useQuery } from '@tanstack/react-query';
import { Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import Link from 'next/link';
import { cn } from '@/lib/utils';
import { agentGraphQueryOptions } from '@/features/platform/conversations/api/queries';
import { environmentKnowledgeBaseQueryOptions } from '@/features/platform/knowledge-bases/api/queries';
import { toolsQueryOptions } from '@/features/platform/tools/api/queries';
import type { Agent } from '@/types/platform';
import { subagentEdgeSubtitle } from '../lib/request-flow';

/**
 * "How requests flow" — User → main agent → everything the main agent can reach, from the same
 * `GET /environments/{envId}/agents/{agentId}/graph` endpoint the conversation X-ray uses (granted
 * tools, linked knowledge bases, subagent edges), enriched with each tool's param count (tools
 * list) and the environment knowledge base's indexing state. Static diagram on the design's
 * dotted canvas; no live traffic is implied.
 */
const kindLabel = (kind: string | null) =>
  !kind ? 'Tool' : kind.length <= 4 ? `${kind.toUpperCase()} tool` : `${kind.charAt(0)}${kind.slice(1).toLowerCase().replaceAll('_', ' ')} tool`;

export function RequestFlowCard({
  envId,
  mainAgent,
  modelLabel,
  agentsHref
}: {
  envId: string;
  mainAgent: Agent;
  modelLabel: string | null;
  agentsHref: string;
}) {
  const { data: graph, isLoading } = useQuery(agentGraphQueryOptions(envId, mainAgent.id));
  const { data: tools } = useQuery(toolsQueryOptions(envId));
  const kb = useQuery({ ...environmentKnowledgeBaseQueryOptions(envId), retry: false });

  const paramCount = (toolId: string) => {
    const props = (tools?.find((t) => t.id === toolId)?.jsonSchema as { properties?: Record<string, unknown> } | undefined)?.properties;
    return props ? Object.keys(props).length : null;
  };

  const nodes: { key: string; title: string; sub: string; kind: 'agent' | 'tool' | 'kb'; warn?: boolean; transfer?: boolean }[] = graph
    ? [
        ...graph.subagents.map((s) => ({
          key: `s-${s.id}`,
          title: s.name ?? s.slug ?? 'Subagent',
          kind: 'agent' as const,
          sub: subagentEdgeSubtitle(s),
          transfer: s.mode === 'TRANSFER'
        })),
        ...graph.tools.map((t) => {
          const n = paramCount(t.id);
          return {
            key: `t-${t.id}`,
            title: t.slug ?? 'tool',
            kind: 'tool' as const,
            sub: n != null ? `${kindLabel(t.kind)} · ${n} ${n === 1 ? 'param' : 'params'}` : kindLabel(t.kind)
          };
        }),
        ...graph.knowledgeBases.map((k) => {
          const same = kb.data && kb.data.id === k.id ? kb.data : null;
          const notIndexed = !!same && same.sources.length > 0 && !same.lastRefreshedAt;
          return {
            key: `k-${k.id}`,
            title: (same as { name?: string } | null)?.name || k.slug || 'Knowledge base',
            kind: 'kb' as const,
            sub: notIndexed ? 'Knowledge · not indexed' : 'Knowledge',
            warn: notIndexed
          };
        })
      ]
    : [];

  return (
    <section className='bg-card border-border flex min-w-0 flex-col overflow-hidden rounded-card border'>
      <header className='border-border flex items-center justify-between border-b px-5 py-3.5'>
        <h3 className='text-ink text-sm font-medium'>How requests flow</h3>
        <Link href={agentsHref} className='text-primary hover:text-primary-hover text-body'>
          Open agents
        </Link>
      </header>
      <div
        className='flex flex-1 items-center overflow-x-auto px-6 py-7'
        style={{ backgroundImage: 'radial-gradient(var(--border) 1px, transparent 1px)', backgroundSize: '16px 16px' }}
      >
        <div className='border-border-strong bg-surface-subtle text-ink flex shrink-0 items-center gap-1.5 rounded-input border px-3.5 py-2.5 text-body'>
          <Icons.user className='text-ink-4 size-[17px]' /> User
        </div>
        <div className='bg-ink-6 h-0.5 w-10 shrink-0' />
        <div className='border-ink bg-card flex shrink-0 flex-col gap-[3px] rounded-tile border-(length:--border-width-thick) px-4 py-3'>
          <div className='text-ink flex items-center gap-1.5 text-sm font-medium'>
            <Icons.agents className='text-brand size-[18px]' />
            {mainAgent.name}
          </div>
          <div className='text-ink-4 text-caption'>Main agent{modelLabel ? ` · ${modelLabel}` : ' · no model'}</div>
        </div>
        {isLoading ? (
          <div className='ml-10 w-56'>
            <Skeleton active paragraph={{ rows: 3 }} title={false} />
          </div>
        ) : nodes.length === 0 ? (
          <div className='text-ink-4 ml-6 max-w-[220px] text-body'>
            No tools, knowledge or subagents yet — {mainAgent.name} answers on its own.
          </div>
        ) : (
          <>
            <div className='bg-ink-6 h-0.5 w-10 shrink-0' />
            <div className='flex shrink-0 flex-col gap-3'>
              {nodes.map((n) => (
                <div
                  key={n.key}
                  className={cn(
                    'flex min-w-[180px] flex-col gap-0.5 rounded-input border px-3.5 py-2.5',
                    n.kind === 'kb' ? 'border-ink-6 bg-surface-subtle border-dashed' : 'border-border-strong bg-card'
                  )}
                >
                  <div
                    className={cn(
                      'text-body',
                      n.kind === 'agent' && 'text-ink font-medium',
                      n.kind === 'tool' && 'text-ink font-mono',
                      n.kind === 'kb' && 'text-ink-3'
                    )}
                  >
                    {n.title}
                  </div>
                  <div className={cn('flex items-center gap-1 text-caption', n.warn ? 'text-warning' : 'text-ink-4')}>
                    {n.transfer && <Icons.arrowRight className='size-3' aria-hidden />}
                    {n.sub}
                  </div>
                </div>
              ))}
            </div>
          </>
        )}
      </div>
    </section>
  );
}
