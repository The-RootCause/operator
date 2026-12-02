'use client';

import { useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import Link from 'next/link';
import { Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import { agentsQueryOptions } from '@/features/platform/agents/api/queries';
import { toolsQueryOptions } from '@/features/platform/tools/api/queries';
import { environmentKnowledgeBaseQueryOptions } from '@/features/platform/knowledge-bases/api/queries';
import { functionQueryOptions, functionsQueryOptions } from '@/features/platform/functions/api/queries';
import { skillQueryOptions, skillsQueryOptions } from '@/features/platform/skills/api/queries';
import { environmentVariablesQueryOptions } from '@/features/platform/environment-variables/api/queries';
import { stateVariablesQueryOptions } from '@/features/platform/state-variables/api/queries';
import { environmentQueryOptions } from '@/features/platform/environments/api/queries';
import { definitionText, type ChangedResource, type ResourceKind } from '../lib/changed-resources';
import { DefinitionDiff } from './definition-diff';
import { FieldDiffCard, fieldChanges, fieldLabel, type FieldChange } from './field-diff';
import type { Environment } from '@/types/platform';
import type { MergePreviewEntry } from '../api/types';

/**
 * Resolves one changed resource (by kind + slug) inside one environment, using the same list
 * endpoints the agents/tools/knowledge pages already call — the merge-preview API itself only
 * returns labels, never content, so the merge preview's centre-pane diff is composed client-side from the two
 * environments' CURRENT definitions (target = what's live there now, source = what the merge would
 * write). Shared with `merge-applied-view.tsx` (deep links) and `conflicts-panel.tsx`.
 */
export function useResourceInEnv(envId: string | undefined, kind: ResourceKind, slug: string) {
  const agents = useQuery({ ...agentsQueryOptions(envId ?? ''), enabled: !!envId && kind === 'agent' });
  const tools = useQuery({ ...toolsQueryOptions(envId ?? ''), enabled: !!envId && kind === 'tool' });
  const kb = useQuery({
    ...environmentKnowledgeBaseQueryOptions(envId ?? ''),
    enabled: !!envId && kind === 'knowledgeBase',
    retry: false
  });
  // Functions and skills: find the id in the list, then load the full definition for the diff.
  const functions = useQuery({ ...functionsQueryOptions(envId ?? ''), enabled: !!envId && kind === 'function' });
  const functionId = kind === 'function' ? (functions.data?.find((f) => f.slug === slug)?.id ?? null) : null;
  const fn = useQuery({ ...functionQueryOptions(envId ?? '', functionId ?? ''), enabled: !!envId && !!functionId });
  const skills = useQuery({ ...skillsQueryOptions(envId ?? ''), enabled: !!envId && kind === 'skill' });
  const skillId = kind === 'skill' ? (skills.data?.find((s) => s.slug === slug)?.id ?? null) : null;
  const skill = useQuery({ ...skillQueryOptions(envId ?? '', skillId ?? ''), enabled: !!envId && !!skillId });
  // Environment-level files (variables.yaml, state/variables.yaml, project.yaml): composed from the
  // rows they declare, in the file's own shape (never variable values).
  const variables = useQuery({ ...environmentVariablesQueryOptions(envId ?? ''), enabled: !!envId && kind === 'variables' });
  const stateVariables = useQuery({
    ...stateVariablesQueryOptions(envId ?? ''),
    enabled: !!envId && kind === 'stateVariables'
  });
  const environment = useQuery({ ...environmentQueryOptions(envId ?? ''), enabled: !!envId && kind === 'project' });
  const projectAgents = useQuery({ ...agentsQueryOptions(envId ?? ''), enabled: !!envId && kind === 'project' });

  if (kind === 'agent') {
    const entity = agents.data?.find((a) => a.slug === slug) ?? null;
    return { entity, name: entity?.name ?? slug, id: entity?.id ?? null, isLoading: agents.isLoading };
  }
  if (kind === 'tool') {
    const entity = tools.data?.find((t) => t.slug === slug) ?? null;
    return { entity, name: slug, id: entity?.id ?? null, isLoading: tools.isLoading };
  }
  if (kind === 'knowledgeBase') {
    const entity = kb.data && kb.data.slug === slug ? kb.data : null;
    return { entity, name: kb.data?.slug ?? slug, id: entity?.id ?? null, isLoading: kb.isLoading };
  }
  if (kind === 'function') {
    const summary = functions.data?.find((f) => f.slug === slug) ?? null;
    const entity = fn.data ?? null;
    return {
      entity,
      name: summary?.name || slug,
      id: functionId,
      isLoading: functions.isLoading || (!!functionId && fn.isLoading)
    };
  }
  if (kind === 'skill') {
    const summary = skills.data?.find((s) => s.slug === slug) ?? null;
    return {
      entity: skill.data ?? null,
      name: summary?.name || slug,
      id: skillId,
      isLoading: skills.isLoading || (!!skillId && skill.isLoading)
    };
  }
  if (kind === 'variables') {
    const declared: Record<string, unknown> = {};
    for (const v of variables.data ?? []) {
      const row = v as { key: string; isSecret?: boolean; type?: string; description?: string | null };
      declared[row.key] = {
        type: row.type ?? 'string',
        secret: !!row.isSecret,
        ...(row.description ? { description: row.description } : {})
      };
    }
    return {
      entity: variables.data && variables.data.length > 0 ? { variables: declared } : null,
      name: 'Variables',
      id: null,
      isLoading: variables.isLoading
    };
  }
  if (kind === 'stateVariables') {
    const declared: Record<string, unknown> = {};
    for (const v of stateVariables.data ?? []) {
      declared[v.key] = {
        type: v.type,
        ...(v.description ? { description: v.description } : {}),
        ...(v.defaultValue !== undefined && v.defaultValue !== null ? { default: v.defaultValue } : {})
      };
    }
    return {
      entity: stateVariables.data && stateVariables.data.length > 0 ? { variables: declared } : null,
      name: 'State variables',
      id: null,
      isLoading: stateVariables.isLoading
    };
  }
  if (kind === 'project') {
    const mainAgentId = (environment.data as { mainAgentId?: string | null } | undefined)?.mainAgentId ?? null;
    const main = projectAgents.data?.find((a) => a.id === mainAgentId) ?? null;
    return {
      entity: main ? { main_agent: main.slug } : null,
      name: 'Project settings',
      id: null,
      isLoading: environment.isLoading || projectAgents.isLoading
    };
  }
  return { entity: null, name: slug, id: null, isLoading: false };
}

export function resourceHref(base: string, envId: string, kind: ResourceKind, id: string | null): string | null {
  const env = `${base}/env/${envId}`;
  if (kind === 'agent') return id ? `${env}/agents/${id}` : `${env}/agents`;
  if (kind === 'tool') return id ? `${env}/tools/${id}` : `${env}/tools`;
  if (kind === 'knowledgeBase') return `${env}/knowledge-bases`;
  if (kind === 'function') return id ? `${env}/functions/${id}` : `${env}/functions`;
  if (kind === 'skill') return id ? `${env}/skills/${id}` : `${env}/skills`;
  if (kind === 'variables' || kind === 'stateVariables') return `${env}/variables`;
  return null;
}

export const KIND_ICON: Record<ResourceKind, typeof Icons.agents> = {
  agent: Icons.agents,
  tool: Icons.tools,
  knowledgeBase: Icons.knowledgeBases,
  function: Icons.functions,
  skill: Icons.skills,
  stateVariables: Icons.variables,
  variables: Icons.variables,
  project: Icons.settings,
  other: Icons.page
};

/**
 * `entry` (gitless merges): the backend's own statement of what the merge does to this resource —
 * the Fields view then shows the target as it is now against the target AFTER the merge (the
 * client-composed target-vs-source diff showed a field only the target changed, which the merge
 * keeps, as about to be overwritten), and lists relation changes (tool grants, KB links, subagent
 * edges, KB sources) the two definitions don't contain. Without it (git-backed) the Fields
 * view stays the client-composed definition diff.
 */
export function ResourceDiffPane({
  resource,
  source,
  target,
  projectBase,
  entry
}: {
  resource: ChangedResource;
  source: Environment;
  target: Environment;
  projectBase: string;
  entry?: MergePreviewEntry;
}) {
  const ours = useResourceInEnv(source.id, resource.kind, resource.slug);
  const theirs = useResourceInEnv(target.id, resource.kind, resource.slug);
  const [view, setView] = useState<'fields' | 'yaml'>('fields');
  const Icon = KIND_ICON[resource.kind];

  const oldText = definitionText(theirs.entity) ?? '';
  const newText = definitionText(ours.entity) ?? '';
  const isLoading = ours.isLoading || theirs.isLoading;
  const sourceHref = resourceHref(projectBase, source.id, resource.kind, ours.id);
  const changes = useMemo(
    () => fieldChanges(oldText ? JSON.parse(oldText) : null, newText ? JSON.parse(newText) : null),
    [oldText, newText]
  );
  const mergeChanges: FieldChange[] | null = entry
    ? entry.changes.map((c) => ({
        key: c.path,
        label: fieldLabel(c.field, c.key),
        before: c.before,
        after: c.after,
        presence: c.key ? (c.change === 'ADDED' ? 'added' : c.change === 'REMOVED' ? 'removed' : undefined) : undefined
      }))
    : null;

  return (
    <div className='flex flex-col gap-3.5'>
      <div className='flex items-center gap-2.5'>
        <Icon className='text-primary size-5 shrink-0' />
        <h3 className='text-ink min-w-0 flex-1 truncate text-base font-semibold'>
          {sourceHref ? (
            <Link href={sourceHref} className='hover:underline'>
              {ours.name || theirs.name}
            </Link>
          ) : (
            ours.name || theirs.name
          )}
        </h3>
        <div className='bg-surface-sunken flex gap-0.5 rounded-nav p-0.5 text-xs'>
          {(['fields', 'yaml'] as const).map((v) => (
            <button
              key={v}
              type='button'
              onClick={() => setView(v)}
              className={cn('rounded-tag px-2.5 py-[3px] transition-colors', view === v ? 'bg-card text-ink font-medium' : 'text-ink-3 hover:text-ink')}
            >
              {v === 'fields' ? 'Fields' : 'YAML'}
            </button>
          ))}
        </div>
      </div>

      {isLoading ? (
        <div className='bg-card border-border rounded-card border p-4'>
          <Skeleton active paragraph={{ rows: 5 }} title={false} />
        </div>
      ) : !ours.entity && !theirs.entity ? (
        <div className='bg-card border-border text-ink-4 rounded-card border p-4 text-body'>
          {resource.kind === 'other'
            ? 'This file has no resource editor — open the repository to inspect it.'
            : `Couldn't load "${resource.label ?? resource.slug}" from either environment.`}
        </div>
      ) : view === 'fields' && entry?.action === 'CONFLICT' ? (
        <div className='bg-card border-border text-ink-3 flex flex-col gap-1.5 rounded-card border p-4 text-body'>
          <span className='text-ink font-medium'>Changed differently on both sides</span>
          <span>
            {entry.conflicts.map((c) => fieldLabel(c.field, c.key)).join(', ')} — choose what {target.name} keeps on the
            Conflicts tab. Everything else merges on its own.
          </span>
        </div>
      ) : view === 'fields' && mergeChanges ? (
        mergeChanges.length === 0 ? (
          <div className='bg-card border-border text-ink-4 rounded-card border p-4 text-body'>
            {target.name} already has everything {source.name} changed here.
          </div>
        ) : (
          mergeChanges.map((c) => (
            <FieldDiffCard key={c.key} change={c} beforeLabel={`${target.branchName} now`} afterLabel={`${target.branchName} after merge`} />
          ))
        )
      ) : oldText === newText ? (
        <div className='bg-card border-border text-ink-4 rounded-card border p-4 text-body'>
          The current definitions match — the change is in history only (e.g. it was reverted on one side).
        </div>
      ) : view === 'fields' ? (
        changes.map((c) => <FieldDiffCard key={c.key} change={c} beforeLabel={target.branchName} afterLabel={source.branchName} />)
      ) : (
        <section className='border-border bg-card overflow-hidden rounded-card border'>
          <DefinitionDiff fileName={`${resource.slug}.json`} oldText={oldText} newText={newText} />
        </section>
      )}
      {!isLoading && (ours.entity || theirs.entity) && (
        <p className='text-ink-5 text-xs'>
          {!theirs.entity && ours.entity
            ? `New on ${source.name} — doesn't exist on ${target.name} yet.`
            : !ours.entity && theirs.entity
              ? `Removed on ${source.name} — merging deletes it from ${target.name}.`
              : mergeChanges && view === 'fields'
                ? `What the merge changes on ${target.name}. Fields only ${target.name} changed are kept.${entry?.resolved ? ' Includes your conflict resolution.' : ''}`
                : `${target.name} as it is now, against ${source.name}. IDs and timestamps are omitted.`}
        </p>
      )}
    </div>
  );
}
