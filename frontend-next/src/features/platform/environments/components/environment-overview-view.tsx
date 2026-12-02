'use client';

import { Icons } from '@/components/icons';
import { SectionCard } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import { agentsQueryOptions } from '@/features/platform/agents/api/queries';
import { modelConfigsQueryOptions } from '@/features/platform/model-configs/api/queries';
import { conversationsQueryOptions } from '@/features/platform/conversations/api/queries';
import { toolCallHistoryQueryOptions } from '@/features/platform/tool-call-history/api/queries';
import { environmentKnowledgeBaseQueryOptions } from '@/features/platform/knowledge-bases/api/queries';
import { conflictsQueryOptions, mergePreviewQueryOptions } from '@/features/platform/merge/api/queries';
import { projectQueryOptions } from '@/features/platform/projects/api/queries';
import { plural } from '@/features/platform/projects/lib/relative-time';
import {
  TrafficSplitsTable,
  useTrafficSplitsView
} from '@/features/platform/traffic-splits/components/traffic-splits-view';
import { environmentQueryOptions, environmentsQueryOptions, environmentSyncSummaryQueryOptions } from '../api/queries';
import { useSetMainAgent } from '../api/mutations';
import { ForkEnvironmentDrawerTrigger } from './create-environment-drawer';
import { RequestFlowCard } from './request-flow-card';
import { DeleteEnvironmentCard } from './delete-environment-card';
import { EnvironmentProtectionCard } from './environment-protection-card';
import { canMergeDirectly } from '../lib/pipeline';
import { effectiveAgentModel } from '../lib/effective-model';
import { modelConfigOptionsQueryOptions } from '@/features/platform/connections/api/queries';
import { editModeLine } from '../lib/protection';
import { useQueries, useQuery, useSuspenseQuery } from '@tanstack/react-query';
import { trafficSplitsQueryOptions } from '@/features/platform/traffic-splits/api/queries';
import { Alert, Button, Modal, Popconfirm, Select, Skeleton } from 'antd';
import dynamic from 'next/dynamic';
import Link from 'next/link';
import * as React from 'react';
import type { Agent, LlmModelConfig } from '@/types/platform';
import { providerLabel, useEnvRunErrors } from '@/features/platform/conversations/lib/run-errors';

// Same SSR-safe dynamic import `agents/components/agent-form.tsx` uses for the chat modal.
const ChatWindow = dynamic(() => import('@/features/chat/components/ChatWindow').then((m) => m.ChatWindow), {
  ssr: false,
  loading: () => <Skeleton active paragraph={{ rows: 6 }} />
});

/**
 * Environment overview. Greeting header (signed-in user's first name, "You're on <branch>"
 * line, Fork + "Chat with <main agent>"), four 24h stat tiles, "How requests flow" (main agent
 * graph) beside "Needs attention", then the traffic-split rules (full CRUD, unchanged) below.
 *
 * Stats are computed from real lists only: conversations in the last 24h
 * (`GET .../conversations?from=`), errored = those whose `currentState` is `ERRORED` (shown as "—"
 * when the backend isn't tracking state yet), tool calls in the last 24h with success rate and
 * median latency (`GET .../tool-call-history?from=`, capped at 1000 rows). No "vs yesterday"
 * deltas and no agent response-time metric exist in the API, so none are shown.
 *
 * Main-agent semantics are unchanged: set once, permanently (`EnvironmentService.setMainAgent`
 * rejects any later change) — the "set main agent" card says so before anyone commits to it.
 */
export function EnvironmentOverviewView({
  orgId,
  projectId,
  envId,
  userName
}: {
  orgId: string;
  projectId: string;
  envId: string;
  userName?: string;
}) {
  const { data: environment } = useSuspenseQuery(environmentQueryOptions(envId));
  const { data: agents } = useSuspenseQuery(agentsQueryOptions(envId));
  const { data: modelConfigs } = useSuspenseQuery(modelConfigsQueryOptions(projectId));
  const [chatOpen, setChatOpen] = React.useState(false);

  const projectBase = `/orgs/${orgId}/projects/${projectId}`;
  const envBase = `${projectBase}/env/${envId}`;
  const mainAgent = agents.find((a) => a.id === environment.mainAgentId) ?? null;
  const { data: modelOptions } = useQuery(modelConfigOptionsQueryOptions(projectId));
  // No model of its own = the project's default chat model (what the backend runs it on).
  const effective = mainAgent
    ? effectiveAgentModel(mainAgent.modelConfigId, modelConfigs, modelOptions)
    : { config: null, inherited: false };
  const modelConfig = effective.config;
  const modelLabel = modelConfig
    ? effective.inherited
      ? `${modelConfig.modelName} (project default)`
      : modelConfig.modelName
    : null;
  const trafficSplits = useTrafficSplitsView({ projectId, envId });
  const { data: project } = useQuery(projectQueryOptions(projectId));
  const isGitless = !!project && (!project.githubRepoOwner || !project.githubRepoName);

  const greeting = useGreeting(userName);

  return (
    <div className='flex flex-col gap-5'>
      <div className='flex flex-wrap items-end justify-between gap-4'>
        <div className='flex min-w-0 flex-col gap-2'>
          <h2 className='text-ink truncate text-display leading-none font-semibold tracking-snug'>{greeting}</h2>
          <div className='text-ink-3 text-body'>
            You&apos;re on <span className='text-ink font-mono'>{environment.branchName}</span>
            {environment.isDefault ? ', which serves production' : ''}.{' '}
            {editModeLine(environment.isProtected, isGitless)}
          </div>
        </div>
        <div className='flex items-center gap-2'>
          <ForkEnvironmentDrawerTrigger projectId={projectId} sourceEnvironment={{ id: environment.id, name: environment.name }} />
          {!environment.isDefault && (
            <Link href={`${envBase}/merge`}>
              <Button className='gap-1.5' icon={<Icons.merge size={17} />}>Changes</Button>
            </Link>
          )}
          {mainAgent && (
            <Button className='gap-1.5' type='primary' icon={<Icons.chat size={17} />} onClick={() => setChatOpen(true)}>
              Chat with {mainAgent.name}
            </Button>
          )}
        </div>
      </div>

      <EnvStats envId={envId} />

      <div className='grid grid-cols-1 gap-5 xl:grid-cols-[minmax(0,1fr)_420px]'>
        {mainAgent ? (
          <RequestFlowCard
            envId={envId}
            mainAgent={mainAgent}
            modelLabel={modelLabel}
            agentsHref={`${envBase}/agents`}
          />
        ) : (
          <SetMainAgentCard envId={envId} agents={agents} />
        )}
        <NeedsAttentionCard
          projectId={projectId}
          envId={envId}
          envBase={envBase}
          projectBase={projectBase}
          mainAgent={mainAgent}
          agents={agents}
          modelConfig={modelConfig}
          isDefault={environment.isDefault}
        />
      </div>

      <SectionCard
        title='Traffic split'
        description="Route a share of this environment's conversations to another environment, consistently by user id."
        action={trafficSplits.trigger}
      >
        <React.Suspense fallback={<Skeleton active paragraph={{ rows: 3 }} />}>
          <TrafficSplitsTable projectId={projectId} envId={envId} onEdit={trafficSplits.openEdit} />
        </React.Suspense>
      </SectionCard>
      {trafficSplits.drawer}

      {project && (
        <EnvironmentProtectionCard orgId={orgId} projectId={projectId} environment={environment} isGitless={isGitless} />
      )}

      {!environment.isDefault && (
        <DeleteEnvironmentCard orgId={orgId} projectId={projectId} environment={environment} />
      )}

      {mainAgent && (
        <Modal
          title={`Chat — ${mainAgent.name}`}
          width={720}
          open={chatOpen}
          onCancel={() => setChatOpen(false)}
          destroyOnHidden
          footer={null}
          styles={{ body: { height: '70vh', overflow: 'hidden', display: 'flex', flexDirection: 'column' } }}
        >
          <ChatWindow envId={envId} agentId={mainAgent.id} />
        </Modal>
      )}
    </div>
  );
}

/**
 * "Good afternoon, Dev" — first word of the signed-in user's name. Time of day is resolved after
 * mount so server and client render the same text (the server's clock/timezone isn't the user's).
 */
function useGreeting(userName?: string): string {
  const first = userName?.trim().split(/\s+/)[0];
  const [part, setPart] = React.useState<string | null>(null);
  React.useEffect(() => {
    const h = new Date().getHours();
    // 05:00–11:59 morning, 12–17 afternoon, otherwise evening (no "Good morning" at 01:00).
    // oxlint-disable-next-line react/set-state-in-effect -- client-only clock read after hydration
    setPart(h >= 5 && h < 12 ? 'Good morning' : h >= 12 && h < 18 ? 'Good afternoon' : 'Good evening');
  }, []);
  const lead = part ?? 'Welcome back';
  return first ? `${lead}, ${first}` : lead;
}

/** The environment overview's stat tile: 12px muted label, 34px/600 value, 12px hint (16px 18px padding). */
function EnvStatTile({ label, value, hint, hintTone }: { label: string; value: React.ReactNode; hint?: React.ReactNode; hintTone?: 'success' }) {
  return (
    <div className='bg-card border-border flex flex-col gap-1.5 rounded-card border px-[18px] py-4'>
      <div className='text-ink-4 text-xs'>{label}</div>
      <div className='text-ink text-display leading-none font-semibold tracking-tight'>{value}</div>
      <div className={hintTone === 'success' ? 'text-success text-xs' : 'text-ink-3 text-xs'}>{hint ?? '\u00a0'}</div>
    </div>
  );
}

function median(values: number[]): number | null {
  if (values.length === 0) return null;
  const s = values.toSorted((a, b) => a - b);
  const mid = Math.floor(s.length / 2);
  return s.length % 2 ? s[mid] : (s[mid - 1] + s[mid]) / 2;
}

function formatMs(ms: number | null): string {
  if (ms == null) return '—';
  return ms >= 1000 ? `${(ms / 1000).toFixed(1)}s` : `${Math.round(ms)}ms`;
}

const loading = (q: { isLoading: boolean }) => (q.isLoading ? <Skeleton.Input active size='small' style={{ height: 34 }} /> : null);

function EnvStats({ envId }: { envId: string }) {
  const runErrors = useEnvRunErrors(envId);
  // Fixed once per mount so the query key is stable.
  const [since] = React.useState(() => new Date(Date.now() - 24 * 3600 * 1000).toISOString());
  const conversations = useQuery(conversationsQueryOptions(envId, { from: since }));
  const toolCalls = useQuery(toolCallHistoryQueryOptions(envId, { from: since, limit: 1000 }));

  const convs = conversations.data ?? [];
  // No conversations at all is a real 0, not "run state not tracked" (a fresh fork showed that).
  const stateTracked = convs.length === 0 || convs.some((c) => c.currentState != null);
  const errored = convs.filter((c) => c.currentState?.toUpperCase() === 'ERRORED').length;
  const calls = toolCalls.data ?? [];
  const ok = calls.filter((c) => c.success).length;
  const latencies = calls.map((c) => c.latencyMs).filter((v): v is number => typeof v === 'number');
  const sorted = latencies.toSorted((a, b) => a - b);
  const p95 = sorted.length ? sorted[Math.min(sorted.length - 1, Math.floor(sorted.length * 0.95))] : null;

  return (
    <div className='grid grid-cols-2 gap-4 lg:grid-cols-4'>
      <EnvStatTile
        label='Conversations · 24h'
        value={loading(conversations) ?? (conversations.isError ? '—' : convs.length)}
        hint={conversations.data ? plural(convs.reduce((n, c) => n + c.messageCount, 0), 'message') : undefined}
      />
      <EnvStatTile
        label='Errored runs'
        value={
          loading(conversations) ??
          (stateTracked ? <span className={errored > 0 ? 'text-danger' : undefined}>{errored}</span> : '—')
        }
        hint={
          conversations.data
            ? stateTracked
              ? convs.length === 0
                ? 'No runs yet'
                : errored === 0
                ? 'None failed'
                : runErrors.allAuth
                  ? 'All from model auth'
                  : 'Check conversations'
              : 'Run state not tracked yet'
            : undefined
        }
      />
      <EnvStatTile
        label='Median tool latency'
        value={loading(toolCalls) ?? formatMs(median(latencies))}
        hint={p95 != null ? `p95 ${formatMs(p95)}` : toolCalls.data ? 'No tool calls yet' : undefined}
      />
      <EnvStatTile
        label='Tool calls'
        value={loading(toolCalls) ?? (toolCalls.isError ? '—' : calls.length)}
        hint={calls.length > 0 ? `${((ok / calls.length) * 100).toFixed(1)}% succeeded` : undefined}
      />
    </div>
  );
}

interface AttentionItem {
  key: string;
  icon: typeof Icons.warning;
  tone: 'danger' | 'warning' | 'neutral';
  title: string;
  body: string;
  href?: string;
  cta?: string;
}

function NeedsAttentionCard({
  projectId,
  envId,
  envBase,
  projectBase,
  mainAgent,
  agents,
  modelConfig,
  isDefault
}: {
  projectId: string;
  envId: string;
  envBase: string;
  projectBase: string;
  mainAgent: Agent | null;
  agents: Agent[];
  modelConfig: LlmModelConfig | null;
  isDefault: boolean;
}) {
  const hasModel = !!modelConfig;
  const runErrors = useEnvRunErrors(envId);
  const { data: environments } = useQuery(environmentsQueryOptions(projectId));
  const { data: project } = useQuery(projectQueryOptions(projectId));
  const defaultEnv = environments?.find((e) => e.isDefault);
  const isGitless = !!project && (!project.githubRepoOwner || !project.githubRepoName);
  const { data: summary } = useQuery(environmentSyncSummaryQueryOptions(envId));
  const { data: conflicts } = useQuery(conflictsQueryOptions(envId));
  const kb = useQuery({ ...environmentKnowledgeBaseQueryOptions(envId), retry: false });
  // Only preview pairs that can merge (fork lineage); the rest 400'd on every load.
  const thisEnv = environments?.find((e) => e.id === envId);
  const mergesWithDefault = !!project && !isDefault && canMergeDirectly(thisEnv, defaultEnv, isGitless);
  const ahead = useQuery({
    ...mergePreviewQueryOptions(envId, mergesWithDefault && defaultEnv ? defaultEnv.id : ''),
    enabled: mergesWithDefault,
    retry: false
  });
  const behind = useQuery({
    ...mergePreviewQueryOptions(mergesWithDefault && defaultEnv ? defaultEnv.id : '', envId),
    enabled: mergesWithDefault && isGitless,
    retry: false
  });

  const { data: modelConfigs } = useQuery(modelConfigsQueryOptions(projectId));
  const { data: splits } = useQuery({ ...trafficSplitsQueryOptions(envId), enabled: isDefault });
  const splitTargets = isDefault && project
    ? [...new Set((splits ?? []).filter((r) => r.enabled && r.percentage > 0).map((r) => r.targetEnvironmentId))].filter((t) =>
        canMergeDirectly(thisEnv, environments?.find((e) => e.id === t), isGitless)
      )
    : [];
  // gitless: what this (default) env has that the target lacks = preview(this → target).aheadBy;
  // git: the target's own preview against this env reports behindBy.
  const splitBehindQs = useQueries({
    queries: splitTargets.map((t) =>
      isGitless ? { ...mergePreviewQueryOptions(envId, t), retry: false } : { ...mergePreviewQueryOptions(t, envId), retry: false }
    )
  });

  const items: AttentionItem[] = [];
  if (!mainAgent) {
    items.push({ key: 'main', icon: Icons.mainAgent, tone: 'warning', title: 'No main agent', body: 'Inbound conversations have no entry agent until one is set.' });
  } else if (!hasModel) {
    items.push({
      key: 'model',
      icon: Icons.models,
      tone: 'danger',
      title: `${mainAgent.name} has no model`,
      body: "It can't reply until a model configuration is selected.",
      href: `${envBase}/agents/${mainAgent.id}`,
      cta: 'Choose a model'
    });
  }
  if (mainAgent && modelConfig && runErrors.latestIsAuth) {
    const using = agents.filter((a) => a.modelConfigId === modelConfig.id).map((a) => a.name);
    const who = using.length === 0 ? mainAgent.name : using.length <= 2 ? using.join(' and ') : `${using.length} agents`;
    items.push({
      key: 'model-auth',
      icon: Icons.apiKeys,
      tone: 'danger',
      title: `${providerLabel(modelConfig.provider)} rejected the API key`,
      body: `${who} can't reply until the key for ${modelConfig.modelName} is updated.`,
      href: `${projectBase}/models`,
      cta: 'Update key'
    });
  }
  const openConflicts = (conflicts ?? []).filter((c) => c.status === 'OPEN').length;
  if (openConflicts > 0) {
    items.push({ key: 'conflicts', icon: Icons.alertCircle, tone: 'danger', title: plural(openConflicts, 'open conflict'), body: 'Choose which version to keep before merging.', href: `${envBase}/merge`, cta: 'Resolve' });
  }
  if (summary && summary.dirty > 0) {
    items.push({ key: 'dirty', icon: Icons.edit, tone: 'warning', title: plural(summary.dirty, 'unpublished draft'), body: 'Changes saved but not yet published to this environment.' });
  }
  if (kb.data && kb.data.sources.length > 0 && !kb.data.lastRefreshedAt) {
    const kbName = (kb.data as { name?: string; slug?: string }).name || (kb.data as { slug?: string }).slug || 'Knowledge';
    const embedding = modelConfigs?.find((c) => c.id === kb.data?.embeddingModelConfigId);
    items.push({
      key: 'kb',
      icon: Icons.knowledgeBases,
      tone: 'warning',
      title: `${kbName} isn't indexed`,
      body: embedding
        ? `${plural(kb.data.sources.length, 'source')} ${kb.data.sources.length === 1 ? 'is' : 'are'} waiting on the embedding model (${providerLabel(embedding.provider)}) — agents can't retrieve from them yet.`
        : `${plural(kb.data.sources.length, 'source')} waiting — agents can't retrieve from them yet.`,
      href: `${envBase}/knowledge-bases`,
      cta: embedding ? 'Fix embedding model' : 'Open knowledge'
    });
  }
  // On the default environment: environments it routes live traffic to that have fallen behind it.
  if (isDefault) {
    splitTargets.forEach((t, i) => {
      const p = splitBehindQs[i]?.data;
      const n = p ? (isGitless ? p.aheadBy : p.behindBy) : 0;
      const target = environments?.find((e) => e.id === t);
      if (!target || n <= 0) return;
      items.push({
        key: `split-behind-${t}`,
        icon: Icons.merge,
        tone: 'neutral',
        title: `${target.name} is ${plural(n, isGitless ? 'change' : 'commit')} behind`,
        body: `Bring it up to date with ${environments?.find((e) => e.id === envId)?.name ?? 'this environment'} before you move more traffic to it.`,
        href: `${envBase}/merge?target=${t}`,
        cta: `Sync ${target.name}`
      });
    });
  }
  if (defaultEnv && !isDefault) {
    const unit = isGitless ? 'change' : 'commit';
    const behindN = isGitless ? (behind.data?.aheadBy ?? 0) : (ahead.data?.behindBy ?? 0);
    if (behindN > 0) {
      items.push({
        key: 'behind',
        icon: Icons.merge,
        tone: 'neutral',
        title: `${plural(behindN, unit)} behind ${defaultEnv.name}`,
        body: `Bring this environment up to date with ${defaultEnv.name} before promoting it.`,
        href: `${projectBase}/env/${defaultEnv.id}/merge?target=${envId}`,
        cta: `Sync from ${defaultEnv.name}`
      });
    }
    const aheadN = isGitless ? (ahead.data?.changedFiles.length ?? 0) : (ahead.data?.aheadBy ?? 0);
    if (aheadN > 0) {
      items.push({
        key: 'ahead',
        icon: Icons.pullRequest,
        tone: 'neutral',
        title: `${plural(aheadN, unit)} not in ${defaultEnv.name}`,
        body: ahead.data && !ahead.data.autoMergeable ? 'Some changed on both sides — resolve conflicts before merging.' : 'Ready to review and merge.',
        href: `${envBase}/merge`,
        cta: 'Review changes'
      });
    }
  }

  return (
    <section className='bg-card border-border flex min-w-0 flex-col rounded-card border'>
      <header className='border-border flex items-center justify-between border-b px-5 py-3.5'>
        <h3 className='text-ink text-sm font-medium'>Needs attention</h3>
        <span className='text-ink-4 text-xs'>{items.length}</span>
      </header>
      {items.length === 0 ? (
        <div className='flex items-center gap-3 px-5 py-3.5 text-body'>
          <Icons.circleCheck className='text-success size-5' />
          <span className='text-ink-3'>Nothing needs attention right now.</span>
        </div>
      ) : (
        <ul className='divide-surface-sunken divide-y'>
          {items.map((it) => (
            <li key={it.key} className='flex gap-3 px-5 py-3.5'>
              <it.icon
                className={cn(
                  'size-5 shrink-0',
                  it.tone === 'danger' ? 'text-danger' : it.tone === 'warning' ? 'text-warning' : 'text-ink-2'
                )}
              />
              <div className='flex min-w-0 flex-1 flex-col gap-1'>
                <div className='text-ink text-body font-medium'>{it.title}</div>
                <div className='text-ink-3 text-xs leading-normal'>{it.body}</div>
                {it.href && (
                  <Link href={it.href} className='text-primary hover:text-primary-hover text-xs'>
                    {it.cta}
                  </Link>
                )}
              </div>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

/**
 * No main agent set yet — a call-to-action instead of an empty graph. The choice is PERMANENT
 * (`EnvironmentService.setMainAgent` 400s any later change), so the copy says so up front.
 */
function SetMainAgentCard({ envId, agents }: { envId: string; agents: Agent[] }) {
  const [selected, setSelected] = React.useState<string | null>(null);
  const setMainAgent = useSetMainAgent(envId);

  return (
    <SectionCard title='How requests flow'>
      <div className='flex flex-col items-center gap-3 py-8 text-center'>
        <Icons.mainAgent className='text-ink-5 size-8' />
        <div className='text-ink text-title font-medium'>No main agent set for this environment</div>
        <p className='text-ink-4 max-w-[440px] text-body'>
          The main agent receives every inbound conversation turn — it answers directly or delegates to
          agents it can see.
        </p>
        <p className='text-danger-text text-body'>This can&apos;t be changed once set — choose carefully.</p>
        {agents.length > 0 ? (
          <div className='mt-2 flex flex-wrap items-center justify-center gap-2'>
            <Select
              style={{ width: 260 }}
              placeholder='Choose an agent…'
              value={selected}
              onChange={setSelected}
              options={agents.map((a) => ({ value: a.id, label: `${a.name} (${a.slug})` }))}
            />
            <Popconfirm
              title='Set main agent'
              description='This is permanent and cannot be undone or changed later. Continue?'
              okText='Set permanently'
              cancelText='Cancel'
              onConfirm={() => selected && setMainAgent.mutate({ mainAgentId: selected })}
              disabled={!selected}
            >
              <Button type='primary' disabled={!selected} loading={setMainAgent.isPending}>
                Set main agent
              </Button>
            </Popconfirm>
          </div>
        ) : (
          <span className='text-ink-4 text-body'>Create an agent in this environment first.</span>
        )}
        {setMainAgent.isError && <Alert type='error' showIcon message='Could not set the main agent. Try again.' />}
      </div>
    </SectionCard>
  );
}

