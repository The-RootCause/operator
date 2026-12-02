'use client';

import { useMemo, useState, type ReactNode } from 'react';
import { useQuery } from '@tanstack/react-query';
import Link from 'next/link';
import { Button, Input, Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import { Mono } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import { getErrorMessage } from '@/lib/platform-api/errors';
import { buildGithubCompareUrl, type RepoGitProvider } from '@/features/platform/projects/lib/repo-url';
import { shortRelativeTime } from '@/features/platform/projects/lib/relative-time';
import { conflictsQueryOptions, conflictDetailQueryOptions } from '../api/queries';
import { useResolveConflict } from '../api/mutations';
import { definitionText, isConflictFor, kindOfEntityType, type ChangedResource } from '../lib/changed-resources';
import { DefinitionDiff } from './definition-diff';
import { fieldChanges, fieldLabel } from './field-diff';
import { KIND_ICON, resourceHref, useResourceInEnv } from './resource-diff-pane';
import type { Environment } from '@/types/platform';
import type { ConflictSide, GitlessFieldChoice, GitlessFieldChoiceInput, MergeConflictSummary } from '../api/types';

/**
 * Conflicts — two real, different kinds of conflict, rendered with one card language:
 *
 * 1. **Merge conflicts** (`resources` prop): entities that changed on both sides since the fork —
 *    gitless preview `CONFLICT` entries / a `status: 'CONFLICT'` merge outcome's
 *    `conflictingFiles`. Gitless ones are persisted (`gitlessConflicts`): each card shows ONLY
 *    the conflicting fields (base / yours / target) with a real choice per field — keep yours, keep
 *    the target's, or edit the merged value — saved via `POST /conflicts/{id}/resolve` and applied by
 *    the next merge, which keeps merging every other field on its own. Editing either side until
 *    they agree still works too (links stay). A conflict with no persisted row yet (preview still
 *    loading it) falls back to the side-by-side definitions card.
 * 2. **Sync conflicts** (`GET /environments/{envId}/conflicts`): persisted `sync_conflicts` rows with
 *    base/ours/theirs detail (`GET /conflicts/{id}/detail`) and a real resolve call
 *    (`POST /conflicts/{id}/resolve`) — a 3-strategy set
 *    (`keep-source`/`keep-target`/`manual`, a plain backend-uninterpreted string), now as the
 *    design's "Keep yours / Keep <target>" buttons under each side instead of a Select.
 */
export interface ConflictProjectRef {
  gitProvider: RepoGitProvider;
  githubRepoOwner?: string | null;
  githubRepoName?: string | null;
}

export function ConflictsPanel({
  envId,
  project,
  source,
  target,
  resources,
  gitlessConflicts = [],
  projectBase
}: {
  envId: string;
  project?: ConflictProjectRef;
  source: Environment;
  target?: Environment;
  resources: ChangedResource[];
  /** This merge's persisted gitless conflict rows (open and resolved), for the current target. */
  gitlessConflicts?: MergeConflictSummary[];
  projectBase: string;
}) {
  const { data: conflicts, isLoading } = useQuery(conflictsQueryOptions(envId));
  const syncOnly = (conflicts ?? []).filter((c) => c.kind !== 'GITLESS_MERGE_CONFLICT');
  const open = syncOnly.filter((c) => c.status === 'OPEN');
  const resolved = syncOnly.filter((c) => c.status !== 'OPEN');
  const rowFor = (r: ChangedResource) => gitlessConflicts.find((c) => c.gitless && isConflictFor(c.gitless, r));
  // Resolved gitless conflicts no longer show up as CONFLICT in the preview — keep them listed so
  // the resolution can be reviewed or changed until the merge applies it.
  const resolvedGitless = gitlessConflicts.filter((c) => c.status === 'RESOLVED' && !resources.some((r) => rowFor(r) === c));

  if (isLoading) return <Skeleton active paragraph={{ rows: 4 }} />;

  if (resources.length === 0 && open.length === 0 && resolved.length === 0 && resolvedGitless.length === 0) {
    return (
      <div className='border-border bg-card flex flex-col items-center gap-2 rounded-card border px-6 py-12 text-center'>
        <span className='bg-success-soft text-success-text inline-flex size-10 items-center justify-center rounded-full'>
          <Icons.circleCheck className='size-5' />
        </span>
        <div className='text-ink text-title font-medium'>No conflicts</div>
        <div className='text-ink-4 text-body'>Nothing changed on both sides — this can merge cleanly.</div>
      </div>
    );
  }

  return (
    <div className='flex flex-col gap-4'>
      {(resources.length > 0 || resolvedGitless.length > 0) && target && (
        <>
          <p className='text-ink-3 flex items-center gap-2.5 text-body'>
            <Icons.info className='text-ink-4 h-[22px] w-[18px] shrink-0' />
            The same fields changed on {target.name} after {source.name} forked. Choose what {target.name} keeps for
            each one — everything else merges on its own.
          </p>
          {resources.map((r) => {
            const row = rowFor(r);
            return row ? (
              <GitlessConflictCard key={r.key} conflict={row} resource={r} envId={envId} source={source} target={target} projectBase={projectBase} />
            ) : (
              <MergeConflictCard key={r.key} resource={r} source={source} target={target} projectBase={projectBase} />
            );
          })}
          {resolvedGitless.map((c) => (
            <GitlessConflictCard key={c.id} conflict={c} envId={envId} source={source} target={target} projectBase={projectBase} />
          ))}
        </>
      )}

      {open.map((c) => (
        <SyncConflictCard key={c.id} conflict={c} envId={envId} project={project} source={source} target={target} />
      ))}

      {resolved.map((c) => (
        <div key={c.id} className='border-border bg-card flex items-center gap-2.5 rounded-card border px-[18px] py-3 text-body'>
          <Icons.circleCheck className='text-success size-[19px]' />
          <span className='text-ink font-semibold'>{c.entityType}</span>
          <Mono className='text-ink-5'>{c.entityId.slice(0, 8)}</Mono>
          <span className='text-ink-4'>{c.status.toLowerCase().replaceAll('_', ' ')}</span>
        </div>
      ))}
    </div>
  );
}

function ConflictShell({ title, icon, status, children }: { title: ReactNode; icon: ReactNode; status: ReactNode; children: ReactNode }) {
  return (
    <section className='border-brand bg-card overflow-hidden rounded-card border-(length:--border-width-thick)'>
      <header className='border-border flex items-center gap-2.5 border-b px-[18px] py-3'>
        {icon}
        <span className='text-ink text-sm font-semibold'>{title}</span>
        <div className='flex-1' />
        {status}
      </header>
      {children}
    </section>
  );
}

function SideHeader({ branch, tone, meta }: { branch: string; tone: 'brand' | 'neutral'; meta?: ReactNode }) {
  return (
    <div className='flex items-center gap-2 text-meta'>
      <span
        className={cn(
          'rounded-badge px-2 py-0.5 font-mono',
          tone === 'brand' ? 'bg-brand-soft text-brand-text' : 'bg-surface-sunken text-ink'
        )}
      >
        {branch}
      </span>
      {meta && <span className='text-ink-4 truncate'>{meta}</span>}
    </div>
  );
}

function ContentBox({ tone, children }: { tone: 'brand' | 'primary'; children: ReactNode }) {
  return (
    <pre
      className={cn(
        'text-ink max-h-64 overflow-auto rounded-input border p-3 font-mono text-meta leading-[1.7] whitespace-pre-wrap',
        tone === 'brand' ? 'bg-brand-soft/50 border-brand-border' : 'bg-primary-softer border-primary-border'
      )}
    >
      {children}
    </pre>
  );
}

const show = (v: unknown) => (v == null ? '— not set on this side —' : typeof v === 'string' ? v : JSON.stringify(v, null, 2));

function MergeConflictCard({
  resource,
  source,
  target,
  projectBase
}: {
  resource: ChangedResource;
  source: Environment;
  target: Environment;
  projectBase: string;
}) {
  const ours = useResourceInEnv(source.id, resource.kind, resource.slug);
  const theirs = useResourceInEnv(target.id, resource.kind, resource.slug);
  const [showDiff, setShowDiff] = useState(false);
  const Icon = KIND_ICON[resource.kind];
  const oursText = definitionText(ours.entity);
  const theirsText = definitionText(theirs.entity);
  const oursHref = resourceHref(projectBase, source.id, resource.kind, ours.id);
  const theirsHref = resourceHref(projectBase, target.id, resource.kind, theirs.id);
  const changes = useMemo(
    () => fieldChanges(theirsText ? JSON.parse(theirsText) : null, oursText ? JSON.parse(oursText) : null),
    [oursText, theirsText]
  );
  const name = ours.name || resource.slug;

  if (ours.isLoading || theirs.isLoading) {
    return (
      <ConflictShell icon={<Icon className='text-brand h-[23px] w-[19px]' />} title={name} status={<span className='text-warning text-xs'>Unresolved</span>}>
        <div className='p-5'>
          <Skeleton active paragraph={{ rows: 3 }} title={false} />
        </div>
      </ConflictShell>
    );
  }

  // One card per field that differs; a removed/added resource (or identical fields) falls back to
  // the whole definition on each side.
  const fields =
    oursText != null && theirsText != null && changes.length > 0
      ? changes.map((c) => ({ key: c.key, title: `${name} · ${c.label.toLowerCase()}`, ours: show(c.after), theirs: show(c.before) }))
      : [{ key: 'all', title: name, ours: oursText ?? '— removed on this side —', theirs: theirsText ?? '— removed on this side —' }];

  return (
    <>
      {fields.map((f, i) => (
        <ConflictShell
          key={f.key}
          icon={<Icon className='text-brand h-[23px] w-[19px]' />}
          title={f.title}
          status={<span className='text-warning text-xs'>Unresolved</span>}
        >
          <div className='divide-border grid grid-cols-1 divide-y md:grid-cols-2 md:divide-x md:divide-y-0'>
            <div className='flex flex-col gap-2.5 px-[18px] py-4'>
              <SideHeader branch={source.branchName} tone='brand' meta='yours' />
              <ContentBox tone='brand'>{f.ours}</ContentBox>
              {oursHref && (
                <Link href={oursHref}>
                  <Button block className='!h-9' icon={<Icons.edit size={17} />}>
                    Edit on {source.name}
                  </Button>
                </Link>
              )}
            </div>
            <div className='flex flex-col gap-2.5 px-[18px] py-4'>
              <SideHeader branch={target.branchName} tone='neutral' meta='current' />
              <ContentBox tone='primary'>{f.theirs}</ContentBox>
              {theirsHref && (
                <Link href={theirsHref}>
                  <Button block className='!h-9' icon={<Icons.edit size={17} />}>
                    Edit on {target.name}
                  </Button>
                </Link>
              )}
            </div>
          </div>
          {i === fields.length - 1 && oursText != null && theirsText != null && (
            <div className='border-border bg-surface-subtle border-t px-[18px] py-3.5'>
              <button
                type='button'
                onClick={() => setShowDiff((v) => !v)}
                className='text-ink hover:text-primary flex items-center gap-2 text-meta font-medium'
              >
                <Icons.diff className='text-primary size-[17px]' />
                {showDiff ? 'Hide full definition diff' : 'Show full definition diff'}
              </button>
              {showDiff && (
                <div className='border-border mt-2 overflow-hidden rounded-tile border'>
                  <DefinitionDiff fileName={`${resource.slug}.json`} oldText={theirsText} newText={oursText} />
                </div>
              )}
            </div>
          )}
        </ConflictShell>
      ))}
    </>
  );
}

/** Which two shas to compare on the provider — `ours...theirs`, else `base...theirs` (a STALE_BASE "ours" is never a real commit). */
function pickCompareShas(conflict: MergeConflictSummary): [string, string] | null {
  if (conflict.oursSha && conflict.theirsSha) return [conflict.oursSha, conflict.theirsSha];
  if (conflict.baseSha && conflict.theirsSha) return [conflict.baseSha, conflict.theirsSha];
  if (conflict.baseSha && conflict.oursSha) return [conflict.baseSha, conflict.oursSha];
  return null;
}

function sideMeta(side: ConflictSide | undefined) {
  if (!side) return undefined;
  const parts = [side.authorName, side.committedAt ? `${shortRelativeTime(side.committedAt)} ago` : null].filter(Boolean);
  return parts.length > 0 ? parts.join(' · ') : undefined;
}

function SyncConflictCard({
  conflict,
  envId,
  project,
  source,
  target
}: {
  conflict: MergeConflictSummary;
  envId: string;
  project?: ConflictProjectRef;
  source: Environment;
  target?: Environment;
}) {
  const resolve = useResolveConflict(envId);
  const { data: detail, isLoading } = useQuery(conflictDetailQueryOptions(conflict.id));
  const [diffSide, setDiffSide] = useState<'ours' | 'theirs' | null>(null);

  const compareShas = pickCompareShas(conflict);
  const compareUrl =
    project && compareShas
      ? buildGithubCompareUrl(project.gitProvider, project.githubRepoOwner, project.githubRepoName, compareShas[0], compareShas[1])
      : null;

  const pending = resolve.isPending ? resolve.variables?.resolutionStrategy : null;
  const doResolve = (strategy: string) => resolve.mutate({ conflictId: conflict.id, resolutionStrategy: strategy });
  const diffContent = diffSide ? detail?.[diffSide].content : null;

  return (
    <ConflictShell
      icon={<Icons.alertCircle className='text-brand h-[23px] w-[19px]' />}
      title={
        <>
          {conflict.entityType} <span className='text-ink-5'>·</span>{' '}
          <span className='text-ink-3 font-normal'>{conflict.kind.replaceAll('_', ' ').toLowerCase()}</span>
        </>
      }
      status={
        <div className='flex items-center gap-3'>
          {compareUrl && (
            <a href={compareUrl} target='_blank' rel='noreferrer' className='text-primary inline-flex items-center gap-1 text-body font-medium'>
              Compare <Icons.externalLink className='size-3.5' />
            </a>
          )}
          <span className='text-warning text-xs'>Unresolved</span>
        </div>
      }
    >
      {isLoading ? (
        <div className='p-5'>
          <Skeleton active paragraph={{ rows: 3 }} title={false} />
        </div>
      ) : (
        <div className='divide-border grid grid-cols-1 divide-y md:grid-cols-2 md:divide-x md:divide-y-0'>
          <div className='flex flex-col gap-2.5 px-[18px] py-4'>
            <SideHeader branch={source.branchName} tone='brand' meta={['yours', sideMeta(detail?.ours)].filter(Boolean).join(' · ')} />
            <ContentBox tone='brand'>{detail?.ours.content ?? '— no committed content on this side —'}</ContentBox>
            <Button block className='!h-9' icon={<Icons.check size={17} />} loading={pending === 'keep-source'} onClick={() => doResolve('keep-source')}>
              Keep yours
            </Button>
          </div>
          <div className='flex flex-col gap-2.5 px-[18px] py-4'>
            <SideHeader branch={target?.branchName ?? 'theirs'} tone='neutral' meta={sideMeta(detail?.theirs)} />
            <ContentBox tone='primary'>{detail?.theirs.content ?? '— no committed content on this side —'}</ContentBox>
            <Button block className='!h-9' icon={<Icons.check size={17} />} loading={pending === 'keep-target'} onClick={() => doResolve('keep-target')}>
              Keep {target?.name ?? 'theirs'}
            </Button>
          </div>
        </div>
      )}
      <div className='border-border bg-surface-subtle flex flex-wrap items-center gap-4 border-t px-[18px] py-3.5 text-meta'>
        <button
          type='button'
          disabled={!detail?.base.content}
          onClick={() => setDiffSide((s) => (s ? null : detail?.theirs.content ? 'theirs' : 'ours'))}
          className='text-ink-3 hover:text-ink flex items-center gap-2 disabled:opacity-50'
        >
          <Icons.diff className='size-4' />
          {diffSide ? 'Hide diff vs base' : 'Diff vs base'}
        </button>
        {diffSide && (
          <div className='flex gap-1'>
            {(['ours', 'theirs'] as const).map((s) => (
              <button
                key={s}
                type='button'
                disabled={!detail?.[s].content}
                onClick={() => setDiffSide(s)}
                className={cn(
                  'rounded-nav px-2 py-0.5 text-xs disabled:opacity-40',
                  diffSide === s ? 'bg-card text-ink border-border border' : 'text-ink-4'
                )}
              >
                {s === 'ours' ? 'Yours' : 'Theirs'}
              </button>
            ))}
          </div>
        )}
        <div className='flex-1' />
        <button
          type='button'
          onClick={() => doResolve('manual')}
          disabled={resolve.isPending}
          className='text-primary hover:text-primary-hover font-medium disabled:opacity-50'
        >
          {pending === 'manual' ? 'Marking…' : 'Mark resolved manually'}
        </button>
      </div>
      {diffSide && detail?.base.content != null && diffContent != null && (
        <div className='border-border border-t'>
          <DefinitionDiff fileName={`${conflict.entityType}.yaml`} oldText={detail.base.content} newText={diffContent} lang='yaml' />
        </div>
      )}
    </ConflictShell>
  );
}

const isTextValue = (v: unknown) => v == null || typeof v === 'string';
const editable = (v: unknown, text: boolean) => (v == null ? '' : text ? String(v) : JSON.stringify(v, null, 2));

type Draft = { choice: GitlessFieldChoice | null; text: string };

/**
 * One persisted gitless merge conflict: only the conflicting fields, each with its base /
 * yours / target values and a choice — keep yours, keep the target's, or edit the merged value
 * (text fields edit as text, structured ones as JSON). "Save resolution" stores the choices; the
 * next merge applies them and merges every other field normally. A delete-vs-change conflict is one
 * whole-definition choice. The stored resolution only applies while neither side changes again —
 * otherwise the backend reopens the conflict with the new values.
 */
function GitlessConflictCard({
  conflict,
  resource,
  envId,
  source,
  target,
  projectBase
}: {
  conflict: MergeConflictSummary;
  resource?: ChangedResource;
  envId: string;
  source: Environment;
  target: Environment;
  projectBase: string;
}) {
  const details = conflict.gitless!;
  const kind = resource?.kind ?? kindOfEntityType(details.entityType);
  const Icon = KIND_ICON[kind];
  const resolve = useResolveConflict(envId);
  const ours = useResourceInEnv(source.id, kind, details.slug);
  const theirs = useResourceInEnv(target.id, kind, details.slug);
  const oursHref = resourceHref(projectBase, source.id, kind, ours.id);
  const theirsHref = resourceHref(projectBase, target.id, kind, theirs.id);
  const name = ours.name || theirs.name || details.slug;
  const wholeEntity = details.conflictKind === 'SOURCE_DELETED' || details.conflictKind === 'TARGET_DELETED';

  const initial = useMemo(() => {
    const out: Record<string, Draft> = {};
    for (const f of details.fields) {
      const saved = details.resolution?.fields?.[f.path];
      const text = isTextValue(f.source) && isTextValue(f.target);
      out[f.path] = {
        choice: saved?.choice ?? null,
        text: editable(saved?.choice === 'CUSTOM' ? saved.value : f.source, text)
      };
    }
    return out;
  }, [details]);
  const [drafts, setDrafts] = useState<Record<string, Draft>>(initial);
  const [error, setError] = useState<string | null>(null);
  const dirty = JSON.stringify(drafts) !== JSON.stringify(initial);
  const resolved = conflict.status === 'RESOLVED' && !dirty;
  const complete = details.fields.every((f) => drafts[f.path]?.choice);
  const pending = resolve.isPending;

  const setChoice = (path: string, choice: GitlessFieldChoice) =>
    setDrafts((d) => ({ ...d, [path]: { ...(d[path] ?? { text: '' }), choice } }));

  function saveFields() {
    setError(null);
    const fields: GitlessFieldChoiceInput[] = [];
    for (const f of details.fields) {
      const draft = drafts[f.path];
      if (!draft?.choice) return;
      if (draft.choice !== 'CUSTOM') {
        fields.push({ path: f.path, choice: draft.choice });
        continue;
      }
      if (isTextValue(f.source) && isTextValue(f.target)) {
        fields.push({ path: f.path, choice: 'CUSTOM', value: draft.text === '' ? null : draft.text });
        continue;
      }
      try {
        fields.push({ path: f.path, choice: 'CUSTOM', value: draft.text.trim() === '' ? null : JSON.parse(draft.text) });
      } catch {
        setError(`${fieldLabel(f.field, f.key)}: not valid JSON.`);
        return;
      }
    }
    resolve.mutate({ conflictId: conflict.id, resolutionStrategy: 'fields', fields }, { onError: (e) => setError(getErrorMessage(e, "Couldn't save the resolution. Try again.")) });
  }

  function keepSide(strategy: 'keep-source' | 'keep-target') {
    setError(null);
    resolve.mutate({ conflictId: conflict.id, resolutionStrategy: strategy }, { onError: (e) => setError(getErrorMessage(e, "Couldn't save the resolution. Try again.")) });
  }

  const status = resolved ? (
    <span className='text-success-text inline-flex items-center gap-1 text-xs'>
      <Icons.circleCheck className='size-3.5' />
      Resolved — applied by the next merge
    </span>
  ) : (
    <span className='text-warning text-xs'>Unresolved</span>
  );

  return (
    <ConflictShell
      icon={<Icon className='text-brand h-[23px] w-[19px]' />}
      title={
        wholeEntity
          ? name
          : `${name} · ${details.fields.length === 1 ? fieldLabel(details.fields[0].field, details.fields[0].key).toLowerCase() : `${details.fields.length} fields`}`
      }
      status={status}
    >
      {wholeEntity ? (
        <div className='flex flex-col gap-3 px-[18px] py-4 text-body'>
          <p className='text-ink-2'>
            {details.conflictKind === 'SOURCE_DELETED'
              ? `Deleted on ${source.name}, but changed on ${target.name} since the fork.`
              : `Deleted on ${target.name}, but changed on ${source.name} since the fork.`}
          </p>
          <div className='grid grid-cols-1 gap-2 md:grid-cols-2'>
            <Button
              block
              className='!h-9'
              icon={<Icons.check size={17} />}
              disabled={!details.keepSourceAllowed || pending}
              type={details.resolution?.fields?.['*']?.choice === 'SOURCE' ? 'primary' : 'default'}
              onClick={() => keepSide('keep-source')}
            >
              {details.conflictKind === 'SOURCE_DELETED' ? `Delete it on ${target.name}` : `Re-create it on ${target.name}`}
            </Button>
            <Button
              block
              className='!h-9'
              icon={<Icons.check size={17} />}
              disabled={pending}
              type={details.resolution?.fields?.['*']?.choice === 'TARGET' ? 'primary' : 'default'}
              onClick={() => keepSide('keep-target')}
            >
              {details.conflictKind === 'SOURCE_DELETED' ? `Keep ${target.name}'s version` : `Keep it deleted on ${target.name}`}
            </Button>
          </div>
          {!details.keepSourceAllowed && (
            <p className='text-ink-4 text-xs'>This is {target.name}&apos;s main agent — it can&apos;t be deleted.</p>
          )}
        </div>
      ) : (
        <div className='divide-border flex flex-col divide-y'>
          {details.fields.map((f) => {
            const draft = drafts[f.path];
            const text = isTextValue(f.source) && isTextValue(f.target);
            return (
              <div key={f.path} className='flex flex-col gap-2.5 px-[18px] py-4'>
                <div className='flex flex-wrap items-baseline justify-between gap-2'>
                  <span className='text-ink text-body font-medium'>{fieldLabel(f.field, f.key)}</span>
                  {details.conflictKind !== 'ADD_ADD' && (
                    <span className='text-ink-4 truncate text-xs'>Before both edits: {show(f.base)}</span>
                  )}
                </div>
                <div className='grid grid-cols-1 gap-3 md:grid-cols-2'>
                  <ChoiceSide
                    branch={source.branchName}
                    tone='brand'
                    meta='yours'
                    value={show(f.source)}
                    active={draft?.choice === 'SOURCE'}
                    label='Keep yours'
                    onClick={() => setChoice(f.path, 'SOURCE')}
                  />
                  <ChoiceSide
                    branch={target.branchName}
                    tone='neutral'
                    meta='current'
                    value={show(f.target)}
                    active={draft?.choice === 'TARGET'}
                    label={`Keep ${target.name}'s`}
                    onClick={() => setChoice(f.path, 'TARGET')}
                  />
                </div>
                {f.customAllowed && (
                  <div className='flex flex-col gap-1.5'>
                    <button
                      type='button'
                      onClick={() => setChoice(f.path, 'CUSTOM')}
                      className={cn(
                        'flex items-center gap-1.5 self-start text-meta font-medium',
                        draft?.choice === 'CUSTOM' ? 'text-primary' : 'text-ink-3 hover:text-ink'
                      )}
                    >
                      <Icons.edit size={15} />
                      {draft?.choice === 'CUSTOM' ? 'Merged value' : 'Edit the merged value'}
                    </button>
                    {draft?.choice === 'CUSTOM' && (
                      <Input.TextArea
                        autoSize={{ minRows: 2, maxRows: 12 }}
                        className={cn(!text && 'font-mono !text-meta')}
                        value={draft.text}
                        onChange={(e) => setDrafts((d) => ({ ...d, [f.path]: { choice: 'CUSTOM', text: e.target.value } }))}
                        placeholder={text ? 'Leave empty to clear it' : 'JSON — leave empty to remove it'}
                      />
                    )}
                  </div>
                )}
              </div>
            );
          })}
        </div>
      )}
      <div className='border-border bg-surface-subtle flex flex-wrap items-center gap-3 border-t px-[18px] py-3.5 text-meta'>
        {oursHref && (
          <Link href={oursHref} className='text-ink-3 hover:text-ink'>
            Edit on {source.name}
          </Link>
        )}
        {theirsHref && (
          <Link href={theirsHref} className='text-ink-3 hover:text-ink'>
            Edit on {target.name}
          </Link>
        )}
        {error && <span className='text-danger-text'>{error}</span>}
        <div className='flex-1' />
        {!wholeEntity && (
          <>
            {details.keepSourceAllowed && (
              <button type='button' disabled={pending} onClick={() => keepSide('keep-source')} className='text-ink-3 hover:text-ink disabled:opacity-50'>
                Keep all yours
              </button>
            )}
            <button type='button' disabled={pending} onClick={() => keepSide('keep-target')} className='text-ink-3 hover:text-ink disabled:opacity-50'>
              Keep all {target.name}&apos;s
            </button>
            <Button type='primary' className='!h-8' disabled={!complete || (resolved && !dirty)} loading={pending} onClick={saveFields}>
              {conflict.status === 'RESOLVED' ? 'Update resolution' : 'Save resolution'}
            </Button>
          </>
        )}
      </div>
    </ConflictShell>
  );
}

function ChoiceSide({
  branch,
  tone,
  meta,
  value,
  active,
  label,
  onClick
}: {
  branch: string;
  tone: 'brand' | 'neutral';
  meta: string;
  value: string;
  active: boolean;
  label: string;
  onClick: () => void;
}) {
  return (
    <div className='flex flex-col gap-2'>
      <SideHeader branch={branch} tone={tone} meta={meta} />
      <ContentBox tone={tone === 'brand' ? 'brand' : 'primary'}>{value}</ContentBox>
      <Button block className='!h-9' type={active ? 'primary' : 'default'} icon={<Icons.check size={17} />} onClick={onClick}>
        {label}
      </Button>
    </div>
  );
}
