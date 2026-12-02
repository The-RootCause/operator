'use client';

import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { useQuery, useQueryClient, useSuspenseQuery } from '@tanstack/react-query';
import { parseAsString, useQueryState } from 'nuqs';
import Link from 'next/link';
import { Button, Select, Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import { Callout } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import { getErrorMessage } from '@/lib/platform-api/errors';
import { environmentQueryOptions, environmentsQueryOptions } from '@/features/platform/environments/api/queries';
import { trafficShare } from '@/features/platform/environments/lib/pipeline';
import { projectQueryOptions } from '@/features/platform/projects/api/queries';
import { providerLabel } from '@/features/platform/projects/lib/repo-url';
import { plural } from '@/features/platform/projects/lib/relative-time';
import { trafficSplitsQueryOptions } from '@/features/platform/traffic-splits/api/queries';
import { mergeKeys, mergePreviewQueryOptions, mergeTargetsQueryOptions, conflictsQueryOptions } from '../api/queries';
import { useMergeEnvironment } from '../api/mutations';
import {
  ACTION_BADGE,
  findPreviewEntry,
  KIND_LABEL,
  KIND_NOUN,
  KIND_ORDER,
  parseChangedResources,
  STATIC_DEFINITION_TYPES,
  type ChangedResource
} from '../lib/changed-resources';
import { definitionTypesQueryOptions } from '@/features/platform/definition-types/api/queries';
import { ConflictsPanel } from './conflicts-panel';
import { KIND_ICON, ResourceDiffPane } from './resource-diff-pane';
import { MergeAppliedView } from './merge-applied-view';
import type { MergeOutcome } from '../api/types';
import { VcsMark } from '@/components/icons/type-icons';

/**
 * Merge preview / merge applied / conflicts — a merge presented as a reviewable
 * change request: `source → target` header with a target picker (`?target=` URL state). The picker
 * only offers environments this one can really merge with (`GET .../merge-targets`: for a gitless
 * project its fork parent and its forks; every other environment 400'd) and defaults to the
 * fork parent; a git-backed project keeps defaulting to the default environment.
 * `Changes`/`Conflicts` underline tabs, and on the Changes tab a three-pane review layout — changed
 * resources (left), a per-resource definition diff (centre, `ResourceDiffPane`) and checks/impact
 * with the merge action (right).
 *
 * Business logic keys on the REAL backend `status` field (`MERGED`/`PULL_REQUEST`/`CONFLICT`, see
 * `../api/types.ts`) — a conflict is a returned
 * outcome, never a thrown error. Gitless projects (no repo — `GitlessDiffService`/
 * `GitlessMergeService`) still force `viaPullRequest: false`; git-backed ones keep the
 * direct-vs-pull-request choice, defaulting to PR when the preview is risky.
 *
 * Not shown (no API behind them): PR number/title/author, commit list, test results, "delete
 * branch after merge", undo.
 */
export function MergeView({ orgId, projectId, envId }: { orgId: string; projectId: string; envId: string }) {
  const queryClient = useQueryClient();
  const { data: source } = useSuspenseQuery(environmentQueryOptions(envId));
  const { data: environments } = useSuspenseQuery(environmentsQueryOptions(projectId));
  const { data: project } = useQuery(projectQueryOptions(projectId));
  const projectBase = `/orgs/${orgId}/projects/${projectId}`;

  const { data: mergeTargets, isLoading: targetsLoading } = useQuery(mergeTargetsQueryOptions(envId));
  const others = useMemo(
    () =>
      (mergeTargets ?? [])
        .map((t) => ({ env: environments.find((e) => e.id === t.environmentId), relation: t.relation }))
        .filter((t): t is { env: (typeof environments)[number]; relation: typeof t.relation } => !!t.env)
        .map((t) => ({ ...t.env, relation: t.relation })),
    [mergeTargets, environments]
  );
  const defaultEnv = environments.find((e) => e.isDefault);
  const [targetParam, setTargetParam] = useQueryState('target', parseAsString);
  const parentEnv = others.find((e) => e.relation === 'PARENT');
  const targetId =
    targetParam && others.some((e) => e.id === targetParam)
      ? targetParam
      : (parentEnv?.id ?? (defaultEnv && others.some((e) => e.id === defaultEnv.id) ? defaultEnv.id : undefined));
  const target = others.find((e) => e.id === targetId);

  const [tab, setTab] = useState<'changes' | 'conflicts'>('changes');
  const [selectedKey, setSelectedKey] = useState<string | null>(null);
  const [viaPullRequestOverride, setViaPullRequestOverride] = useState<boolean | null>(null);
  const [result, setResult] = useState<{ outcome: MergeOutcome; resources: ChangedResource[] } | null>(null);

  const preview = useQuery(mergePreviewQueryOptions(envId, targetId ?? ''));
  const { data: syncConflicts } = useQuery(conflictsQueryOptions(envId));
  // A gitless preview records the current conflicts server-side (with field detail) — refresh the
  // conflicts list whenever a new preview lands so the Conflicts tab matches it.
  useEffect(() => {
    if (preview.dataUpdatedAt) void queryClient.invalidateQueries({ queryKey: mergeKeys.conflicts(envId) });
  }, [preview.dataUpdatedAt, queryClient, envId]);
  const { data: defaultSplits } = useQuery({
    ...trafficSplitsQueryOptions(defaultEnv?.id ?? ''),
    enabled: !!defaultEnv
  });
  const mergeMutation = useMergeEnvironment(envId);

  // Which repo files belong to which resource kind: the backend's registry, else the static list.
  const { data: servedTypes } = useQuery(definitionTypesQueryOptions());
  const definitionTypes = servedTypes && servedTypes.length > 0 ? servedTypes : STATIC_DEFINITION_TYPES;
  const resources = useMemo(
    () => parseChangedResources(preview.data?.changedFiles ?? [], definitionTypes),
    [preview.data, definitionTypes]
  );
  const previewConflicts = resources.filter((r) => r.action === 'CONFLICT');
  const outcomeConflicts =
    result?.outcome.status === 'CONFLICT' ? parseChangedResources(result.outcome.conflictingFiles, definitionTypes) : [];
  const conflictResources = [...previewConflicts, ...outcomeConflicts.filter((c) => !previewConflicts.some((p) => p.slug === c.slug && p.kind === c.kind))];
  // Gitless merge conflicts for THIS target are the persisted twins of the preview's CONFLICT
  // entries (counted once, via the preview); other targets' rows aren't this merge's business.
  const otherSync = (syncConflicts ?? []).filter((c) => c.kind !== 'GITLESS_MERGE_CONFLICT');
  const gitlessRows = (syncConflicts ?? []).filter(
    (c) => c.kind === 'GITLESS_MERGE_CONFLICT' && c.direction !== 'INCOMING' && c.targetEnvironmentId === targetId
  );
  // Conflicts another environment's merge INTO this one is waiting on — shown here too
  // (labelled with their direction) and resolved on that environment's merge page.
  const incomingBySource = new Map<string, number>();
  for (const c of syncConflicts ?? []) {
    if (c.direction === 'INCOMING' && c.status === 'OPEN' && c.sourceEnvironmentId) {
      incomingBySource.set(c.sourceEnvironmentId, (incomingBySource.get(c.sourceEnvironmentId) ?? 0) + 1);
    }
  }
  const incoming = [...incomingBySource.entries()].map(([sourceId, count]) => ({
    sourceId,
    count,
    env: environments.find((e) => e.id === sourceId)
  }));
  const openSyncConflicts = otherSync.filter((c) => c.status === 'OPEN').length;
  const conflictCount = conflictResources.length + openSyncConflicts;
  const resolvedSync = otherSync.length - openSyncConflicts + gitlessRows.filter((c) => c.status === 'RESOLVED').length;
  const conflictTotal = conflictCount + resolvedSync;

  const isGitless = !!project && (!project.githubRepoOwner || !project.githubRepoName);
  const risky = !!preview.data && (!preview.data.autoMergeable || preview.data.diverged);
  const viaPullRequest = !isGitless && (viaPullRequestOverride ?? risky);
  const selected = resources.find((r) => r.key === selectedKey) ?? resources[0];
  const changeCount = resources.length;
  const blocked = isGitless && previewConflicts.length > 0;

  function selectTarget(id: string) {
    void setTargetParam(id);
    setViaPullRequestOverride(null);
    setResult(null);
    setSelectedKey(null);
  }

  function handleMerge() {
    if (!targetId) return;
    const snapshot = resources;
    mergeMutation.mutate(
      { targetEnvironmentId: targetId, viaPullRequest },
      {
        onSuccess: (outcome) => {
          setResult({ outcome, resources: snapshot });
          if (outcome.status === 'CONFLICT') setTab('conflicts');
          // A merge rewrites the target's agents/tools/KBs — refresh everything that might show them.
          else void queryClient.invalidateQueries();
        }
      }
    );
  }

  if (result && target && result.outcome.status !== 'CONFLICT') {
    return (
      <MergeAppliedView
        outcome={result.outcome}
        resources={result.resources}
        source={source}
        target={target}
        project={project}
        projectBase={projectBase}
        trafficPct={target.isDefault ? trafficShare(target, defaultEnv?.id, defaultSplits) : null}
        onDone={() => setResult(null)}
      />
    );
  }

  const statusPill = !target ? null : preview.isLoading ? null : conflictCount > 0 ? (
    <StatusPill tone='warning' icon={<Icons.warning className='size-3.5' />}>
      {plural(conflictCount, 'conflict')} to resolve
    </StatusPill>
  ) : changeCount === 0 && preview.data ? (
    <StatusPill tone='neutral'>Nothing to merge</StatusPill>
  ) : preview.data ? (
    <StatusPill tone='success' icon={<Icons.circleCheck className='size-3.5' />}>
      Ready to merge
    </StatusPill>
  ) : null;

  return (
    <div className='flex min-h-full flex-1 flex-col'>
      <header className='bg-card border-border flex flex-col gap-3.5 border-b px-4 pt-[22px] md:px-8'>
        <div className='flex items-start gap-3.5'>
          <div className='flex min-w-0 flex-1 flex-col gap-2'>
            <div className='flex flex-wrap items-center gap-2.5 pr-0'>
              <h2 className='text-ink text-2xl font-semibold tracking-tight'>
                {target ? `Merge ${source.name} into ${target.name}` : `Merge ${source.name}`}
              </h2>
              {statusPill}
              {tab === 'conflicts' && conflictTotal > 0 && (
                <div className='text-ink-3 ml-auto flex items-center gap-2 text-meta'>
                  Resolved {resolvedSync} of {conflictTotal}
                  <div className='bg-surface-sunken h-1.5 w-[120px] overflow-hidden rounded-full'>
                    <div className='bg-primary h-full' style={{ width: `${(resolvedSync / conflictTotal) * 100}%` }} />
                  </div>
                </div>
              )}
            </div>
            {/* The conflicts tab drops the branch row + "Test branch" (title, status, progress only). */}
            <div className={cn('text-ink-3 flex flex-wrap items-center gap-2 text-body', tab === 'conflicts' && 'hidden')}>
              <span className='bg-brand-soft text-brand-text flex h-7 items-center gap-1.5 rounded-button px-2.5 font-mono text-xs'>
                <VcsMark project={project} size={15} />
                {source.branchName}
              </span>
              <Icons.arrowRight className='text-ink-5 size-[18px]' />
              <Select
                value={targetId}
                onChange={selectTarget}
                placeholder='Choose target…'
                variant='outlined'
                popupMatchSelectWidth={false}
                suffixIcon={<Icons.chevronDown className='text-ink-4 size-[15px]' />}
                className='h-7 min-w-[110px] [&_.ant-select-selector]:!px-2.5'
                loading={targetsLoading}
                notFoundContent={targetsLoading ? 'Loading…' : 'No environment to merge with'}
                // Always render the picked env's own label — never the raw id.
                labelRender={({ value }) => {
                  const env = others.find((e) => e.id === value);
                  return env ? <TargetLabel env={env} /> : <span className='text-ink-4 text-xs'>Choose target…</span>;
                }}
                options={others.map((env) => ({
                  value: env.id,
                  label: <TargetLabel env={env} />
                }))}
              />
              {target && preview.data && (
                <span className='ml-1.5'>
                  {plural(changeCount, isGitless ? 'change' : 'file')}
                  {!isGitless && ` · ${plural(preview.data.aheadBy, 'commit')} ahead`}
                </span>
              )}
            </div>
          </div>
          <Link href={`${projectBase}/env/${envId}`} className={cn(tab === 'conflicts' && 'hidden')}>
            <Button className='gap-1.5 px-3' icon={<Icons.chat size={17} />}>
              Test branch
            </Button>
          </Link>
        </div>
        <div className='text-ink-3 flex gap-6 text-body'>
          <MergeTab active={tab === 'changes'} onClick={() => setTab('changes')} icon={Icons.diff} count={target ? changeCount : undefined}>
            Changes
          </MergeTab>
          <MergeTab
            active={tab === 'conflicts'}
            onClick={() => setTab('conflicts')}
            icon={Icons.warning}
            count={conflictCount}
            warn={conflictCount > 0}
          >
            Conflicts
          </MergeTab>
        </div>
      </header>

      {incoming.length > 0 && (
        <div className='flex flex-col gap-2 px-4 pt-4 md:px-8'>
          {incoming.map((i) => (
            <Callout key={i.sourceId} tone='warning' icon={<Icons.warning className='size-4' />}>
              {plural(i.count, 'open conflict')} in merging {i.env?.name ?? 'another environment'} into {source.name}.{' '}
              <Link
                href={`${projectBase}/env/${i.sourceId}/merge?target=${envId}`}
                className='text-primary hover:text-primary-hover'
              >
                Resolve on {i.env?.name ?? 'its'} merge page
              </Link>
            </Callout>
          ))}
        </div>
      )}

      {!target ? (
        <div className='px-4 py-10 md:px-8'>
          <Callout tone='neutral' icon={<Icons.branch className='size-4' />}>
            {targetsLoading
              ? 'Loading the environments this one can merge with…'
              : others.length === 0
                ? isGitless
                  ? `${source.name} wasn't forked from another environment and has no forks — fork it first, then merge the fork back.`
                  : 'This project has only one environment — fork it first, then merge the fork back.'
                : 'Pick a target environment above to preview what this merge would change.'}
          </Callout>
        </div>
      ) : tab === 'conflicts' ? (
        <div className='flex flex-col gap-4 px-4 py-[22px] md:px-8'>
          {result?.outcome.status === 'CONFLICT' && (
            <Callout tone='danger' icon={<Icons.alertCircle className='size-4' />}>
              {isGitless
                ? `Nothing was merged — ${plural(outcomeConflicts.length, 'resource')} changed on both sides. Merges apply all-or-nothing.`
                : `This couldn't be merged directly. Open a pull request instead — ${providerLabel(project?.gitProvider)}'s merge UI is where file conflicts like these get resolved.`}
            </Callout>
          )}
          <ConflictsPanel
            envId={envId}
            project={project}
            source={source}
            target={target}
            resources={conflictResources}
            gitlessConflicts={gitlessRows}
            projectBase={projectBase}
          />
        </div>
      ) : preview.isLoading ? (
        <div className='px-4 py-6 md:px-8'>
          <Skeleton active paragraph={{ rows: 6 }} />
        </div>
      ) : preview.isError ? (
        <div className='px-4 py-6 md:px-8'>
          <Callout tone='danger' icon={<Icons.alertCircle className='size-4' />}>
            <div className='font-medium'>Could not load the merge preview</div>
            <div>{getErrorMessage(preview.error, 'Something went wrong loading this merge preview.')}</div>
          </Callout>
        </div>
      ) : (
        <div className='grid flex-1 grid-cols-1 lg:grid-cols-[250px_minmax(0,1fr)_340px]'>
          {/* Left — changed resources */}
          <aside className='bg-card border-border flex flex-col gap-1 border-b px-3 py-4 text-body lg:border-r lg:border-b-0'>
            <div className='text-ink-5 px-2 pt-1 pb-2 text-caption font-medium tracking-eyebrow uppercase'>Changed resources</div>
            <div className='flex flex-col gap-1'>
              {changeCount === 0 && (
                <div className='text-ink-4 px-2 text-body'>
                  {source.name} has nothing {target.name} doesn&apos;t already have.
                </div>
              )}
              {KIND_ORDER.map((kind) => {
                const group = resources.filter((r) => r.kind === kind);
                if (group.length === 0) return null;
                const GroupIcon = KIND_ICON[kind];
                return (
                  <div key={kind} className='flex flex-col gap-1 [&+&]:pt-1.5'>
                    <div className='text-ink-3 flex items-center gap-1.5 px-2 py-1 text-xs'>
                      <GroupIcon className='size-[15px]' />
                      {KIND_LABEL[kind]}
                    </div>
                    {group.map((r) => {
                      const badge = r.action ? ACTION_BADGE[r.action] : null;
                      const active = selected?.key === r.key;
                      return (
                        <button
                          key={r.key}
                          type='button'
                          onClick={() => setSelectedKey(r.key)}
                          className={cn(
                            'text-ink flex w-full items-center gap-2 rounded-button px-2.5 py-2 text-left transition-colors',
                            active ? 'bg-primary-softer font-medium' : 'hover:bg-surface-subtle'
                          )}
                        >
                          <span
                            className={cn(
                              'inline-flex size-[18px] shrink-0 items-center justify-center rounded-tag text-2xs font-bold',
                              badge ? PILL_BG[badge.tone] : 'bg-surface-sunken text-ink-4'
                            )}
                          >
                            {badge?.letter ?? '•'}
                          </span>
                          <span className={cn('truncate', r.kind !== 'agent' && !r.label && 'font-mono text-xs')}>{r.label ?? r.slug}</span>
                        </button>
                      );
                    })}
                  </div>
                );
              })}
            </div>
            <div className='bg-surface-sunken text-ink-2 mt-auto flex flex-col gap-1.5 rounded-input p-2.5 text-xs'>
              {isGitless ? (
                <>
                  <Row label='Changes to apply' value={resources.length - previewConflicts.length} />
                  <Row label='Conflicts' value={previewConflicts.length} />
                </>
              ) : (
                <>
                  <Row label={`Ahead of ${target.name}`} value={plural(preview.data?.aheadBy ?? 0, 'commit')} />
                  <Row label={`Behind ${target.name}`} value={preview.data?.behindBy ?? 0} />
                </>
              )}
            </div>
          </aside>

          {/* Centre — selected resource diff */}
          <section className='min-w-0 px-4 py-[22px] md:px-7'>
            {selected ? (
              <ResourceDiffPane
                resource={selected}
                source={source}
                target={target}
                projectBase={projectBase}
                entry={findPreviewEntry(preview.data?.entries, selected)}
              />
            ) : (
              <div className='text-ink-4 flex h-full items-center justify-center text-body'>Nothing to review.</div>
            )}
          </section>

          {/* Right — checks, impact, merge action */}
          <aside className='bg-card border-border flex flex-col gap-4 border-t p-[22px] lg:border-t-0 lg:border-l'>
            <div className='flex flex-col gap-2.5'>
              <SideEyebrow>Checks</SideEyebrow>
              <ul className='flex flex-col gap-2.5 text-body'>
                {isGitless ? (
                  previewConflicts.length === 0 ? (
                    <Check ok>No conflicts with {target.name}</Check>
                  ) : (
                    <Check ok={false}>{plural(previewConflicts.length, 'resource')} changed on both sides</Check>
                  )
                ) : (
                  <>
                    <Check ok={!!preview.data?.autoMergeable}>
                      {preview.data?.autoMergeable ? 'Can merge automatically' : 'May need manual resolution'}
                    </Check>
                    {preview.data?.diverged && <Check ok={false}>Branches have diverged</Check>}
                    {(preview.data?.behindBy ?? 0) > 0 && (
                      <Check ok={false}>
                        {plural(preview.data?.behindBy ?? 0, 'commit')} behind {target.name}
                      </Check>
                    )}
                  </>
                )}
                {openSyncConflicts > 0 && <Check ok={false}>{plural(openSyncConflicts, 'open sync conflict')}</Check>}
              </ul>
            </div>
            <div className='bg-border h-px' />
            <div className='flex flex-col gap-2.5'>
              <SideEyebrow>Impact</SideEyebrow>
              <ul className='text-ink flex flex-col gap-2.5 text-body'>
                <li className='flex items-center gap-2'>
                  <Icons.bolt className='text-brand size-[18px] shrink-0' />
                  {target.isDefault
                    ? (() => {
                        const pct = trafficShare(target, defaultEnv?.id, defaultSplits);
                        return pct == null
                          ? `Goes live on ${target.name}`
                          : pct === 100
                            ? 'Goes live for all traffic'
                            : `Goes live for ${pct}% of traffic`;
                      })()
                    : `Applies to ${target.name} only`}
                </li>
                {KIND_ORDER.filter((k) => k !== 'other').flatMap((k) => {
                  const ofKind = resources.filter((r) => r.kind === k);
                  const noun = KIND_NOUN[k];
                  const KindIcon = KIND_ICON[k];
                  // Say what happens per action — an added tool isn't an "update". Git-backed
                  // previews have no per-file action (null), so those stay "Updates".
                  const groups: [string, number][] = [
                    ['Adds', ofKind.filter((r) => r.action === 'ADDED').length],
                    ['Updates', ofKind.filter((r) => r.action === 'MODIFIED' || r.action == null).length],
                    ['Removes', ofKind.filter((r) => r.action === 'DELETED').length]
                  ];
                  return groups
                    .filter(([, n]) => n > 0)
                    .map(([verb, n]) => (
                      <li key={`${k}-${verb}`} className='flex items-center gap-2'>
                        <KindIcon className='text-ink-4 size-[18px] shrink-0' />
                        {verb} {plural(n, noun)}
                      </li>
                    ));
                })}
              </ul>
            </div>

            <div className='border-border bg-surface-subtle mt-auto flex flex-col gap-2.5 rounded-tile border p-3.5'>
              {!isGitless && (
                <div className='bg-surface-sunken grid grid-cols-2 gap-1 rounded-input p-1 text-meta'>
                  {[
                    { pr: false, label: 'Merge directly' },
                    { pr: true, label: 'Pull request' }
                  ].map((o) => (
                    <button
                      key={o.label}
                      type='button'
                      onClick={() => setViaPullRequestOverride(o.pr)}
                      className={cn(
                        'rounded-nav px-2 py-1.5 font-medium transition-colors',
                        viaPullRequest === o.pr ? 'bg-card text-ink shadow-sm' : 'text-ink-4 hover:text-ink'
                      )}
                    >
                      {o.label}
                    </button>
                  ))}
                </div>
              )}
              <Button
                type='primary'
                size='large'
                block
                className='!h-[42px] !rounded-input !text-sm'
                icon={viaPullRequest ? <Icons.pullRequest size={18} /> : <Icons.merge size={18} />}
                loading={mergeMutation.isPending}
                disabled={changeCount === 0 || blocked}
                onClick={handleMerge}
              >
                {viaPullRequest ? 'Open pull request' : `Merge into ${target.name}`}
              </Button>
              {mergeMutation.isError && (
                <div className='text-danger-text text-xs'>
                  {getErrorMessage(mergeMutation.error, 'The merge failed. Try again.')}
                </div>
              )}
              <div className='text-ink-4 text-center text-label'>
                {blocked
                  ? 'Resolve the conflicts first — merges apply all-or-nothing.'
                  : isGitless
                    ? 'Applied all-or-nothing, straight to the target.'
                    : viaPullRequest
                      ? `Reviewed and merged on ${providerLabel(project?.gitProvider)}.`
                      : `Creates a merge commit on ${target.branchName}.`}
                {risky && !viaPullRequest && !isGitless && ' A pull request is recommended here.'}
              </div>
            </div>
          </aside>
        </div>
      )}
    </div>
  );
}

/** Target picker label: branch, lock when protected, and how it's related to this environment. */
function TargetLabel({ env }: { env: { branchName: string; isProtected: boolean; relation: 'PARENT' | 'CHILD' | 'BRANCH' } }) {
  return (
    <span className='text-ink inline-flex items-center gap-1.5 font-mono text-xs'>
      {env.isProtected && <Icons.lock className='size-[15px]' />}
      {env.branchName}
      {env.relation !== 'BRANCH' && (
        <span className='text-ink-4 font-sans'>{env.relation === 'PARENT' ? 'forked from' : 'fork'}</span>
      )}
    </span>
  );
}

const PILL_BG = {
  success: 'bg-success-soft text-success-text',
  warning: 'bg-warning-soft text-warning-text',
  danger: 'bg-danger-soft text-danger-text',
  brand: 'bg-brand-soft text-brand-text'
} as const;

function Row({ label, value }: { label: string; value: ReactNode }) {
  return (
    <div className='flex items-center justify-between gap-2'>
      <span>{label}</span>
      <span className='font-semibold'>{value}</span>
    </div>
  );
}

function Check({ ok, children }: { ok: boolean; children: ReactNode }) {
  return (
    <li className='text-ink flex items-center gap-2'>
      {ok ? (
        <Icons.circleCheck className='text-success size-[18px] shrink-0' />
      ) : (
        <Icons.warning className='text-warning size-[18px] shrink-0' />
      )}
      <span className='flex-1'>{children}</span>
    </li>
  );
}

function SideEyebrow({ children }: { children: ReactNode }) {
  return <div className='text-ink-5 text-caption font-medium tracking-eyebrow uppercase'>{children}</div>;
}

const STATUS_TONE = {
  success: 'bg-success-soft text-success-text',
  warning: 'bg-warning-soft text-warning-text',
  neutral: 'bg-surface-sunken text-ink-3'
} as const;

/** Merge preview / conflicts title-row status chip: 12px/500, 3px 10px, leading 14px icon. */
function StatusPill({ tone, icon, children }: { tone: keyof typeof STATUS_TONE; icon?: ReactNode; children: ReactNode }) {
  return (
    <span className={cn('inline-flex items-center gap-[5px] rounded-full px-2.5 py-[3px] text-xs font-medium', STATUS_TONE[tone])}>
      {icon}
      {children}
    </span>
  );
}

/** Underline tab (13px, 12px bottom padding, 2px primary rule when active) with a count chip. */
export function MergeTab({
  active,
  onClick,
  icon: Icon,
  count,
  warn,
  children
}: {
  active: boolean;
  onClick: () => void;
  icon: typeof Icons.diff;
  count?: number;
  warn?: boolean;
  children: ReactNode;
}) {
  return (
    <button
      type='button'
      onClick={onClick}
      className={cn(
        '-mb-px flex shrink-0 items-center gap-1.5 border-b-2 pb-3 whitespace-nowrap transition-colors',
        active ? 'border-primary text-ink font-medium' : 'hover:text-ink border-transparent'
      )}
    >
      <Icon className={cn('h-5 w-[17px]', active && (warn ? 'text-warning' : 'text-primary'))} />
      {children}
      {count != null && (
        <span
          className={cn(
            'rounded-full px-1.5 text-caption font-normal',
            warn ? 'bg-warning-soft text-warning-text' : active ? 'bg-primary-soft text-primary-text' : 'bg-surface-sunken'
          )}
        >
          {count}
        </span>
      )}
    </button>
  );
}

