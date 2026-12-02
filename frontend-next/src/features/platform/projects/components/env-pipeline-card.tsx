'use client';

import Link from 'next/link';
import { useState } from 'react';
import { useEnvRunErrors } from '@/features/platform/conversations/lib/run-errors';
import { Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import { ROLE_PILL, type EnvRole } from '@/features/platform/environments/lib/pipeline';
import { plural } from '../lib/relative-time';
import type { Environment, EnvironmentSyncSummary, MergePreviewResult } from '@/types/platform';
import { VcsMark, type VcsProject } from '@/components/icons/type-icons';

/**
 * One environment card in the project overview's environment grid. No promote arrows: the
 * platform has no promotion order between environments — the only real relationship is "can be
 * merged with the default environment", which is exactly what the merge preview answers. Every
 * line is backed by real data:
 * - ahead/behind vs the default env — `GET /environments/{id}/merge-preview` in both directions
 *   (gitless: definition changes since the merge base, git: commits; gitless "behind" is read
 *   from the reverse preview's `aheadBy`, which equals this preview's `behindBy`). When the preview is rejected
 *   (gitless: no direct fork relationship with the default env, e.g. a blank "New environment" or
 *   a fork of another fork) the card says so and offers no merge action, instead of implying one;
 * - traffic share — the default env's traffic-split rules (see `environments/lib/pipeline.ts`);
 * - publish health — `GET /environments/{id}/sync-summary`;
 * - today's runs — conversation list since midnight + errored-run classification (`useEnvRunErrors`).
 * The production (default) card uses the design's inverse surface.
 */
export interface PipelineCardData {
  env: Environment;
  role: EnvRole;
  share: number | null;
  summary?: EnvironmentSyncSummary;
  ahead?: MergePreviewResult;
  behind?: MergePreviewResult;
  previewLoading: boolean;
  /** The default env's merge preview for this env was rejected (no direct fork relationship). */
  previewUnavailable: boolean;
}

export function EnvPipelineCard({
  data,
  defaultEnv,
  isGitless,
  project,
  envBase
}: {
  data: PipelineCardData;
  defaultEnv?: Environment;
  isGitless: boolean;
  /** The project: a plain branch environment shows its git provider mark (or the versioned glyph). */
  project?: VcsProject | null;
  envBase: (envId: string) => string;
}) {
  const { env, role, share, summary, ahead, behind, previewLoading, previewUnavailable } = data;
  const inverse = env.isDefault;
  const pill = ROLE_PILL[role];
  const RoleIcon = role === 'production' ? Icons.world : role === 'canary' ? Icons.flask : Icons.gitFork;
  const unit = isGitless ? 'change' : 'commit';
  const aheadN = ahead?.aheadBy ?? 0;
  const behindN = isGitless ? (behind?.aheadBy ?? 0) : (ahead?.behindBy ?? 0);
  // `autoMergeable` (not `diverged`): a diverged gitless merge can still be clean. On git
  // `autoMergeable` is `!diverged`, so nothing changes there.
  const conflicts = ahead ? !ahead.autoMergeable : false;

  const lines: { icon: typeof Icons.check; text: string; tone?: 'danger' | 'warning' | 'success' | 'muted' }[] = [];
  if (!env.isDefault && defaultEnv && previewUnavailable) {
    lines.push({
      icon: Icons.gitFork,
      text: isGitless ? `Not forked from ${defaultEnv.name} · can't merge into it` : `Can't compare with ${defaultEnv.name}`,
      tone: 'muted'
    });
  } else if (!env.isDefault && defaultEnv) {
    if (aheadN > 0) lines.push({ icon: Icons.arrowUp, text: `${plural(aheadN, unit)} ahead of ${defaultEnv.name}` });
    if (behindN > 0) lines.push({ icon: Icons.arrowDown, text: `${plural(behindN, unit)} behind ${defaultEnv.name}`, tone: 'warning' });
    if (conflicts) lines.push({ icon: Icons.alertCircle, text: `Conflicts with ${defaultEnv.name}`, tone: 'danger' });
    if (!previewLoading && ahead && aheadN === 0 && behindN === 0)
      lines.push({ icon: Icons.circleCheck, text: `In sync with ${defaultEnv.name}`, tone: 'success' });
  }
  // Today's runs in this environment (real conversation list + errored-run classification).
  const [sinceMidnight] = useState(() => Date.now() - new Date().setHours(0, 0, 0, 0));
  const runs = useEnvRunErrors(env.id, sinceMidnight);
  const chats = runs.conversations?.length ?? 0;
  if (share != null) {
    lines.push({
      icon: Icons.route,
      text:
        share === 0
          ? chats > 0
            ? `No live traffic · ${plural(chats, 'test chat')}`
            : 'No live traffic'
          : env.isDefault && share === 100
            ? 'Serves all traffic'
            : `${share}% of live traffic`,
      tone: share === 0 ? 'muted' : undefined
    });
  }
  if (runs.errored.length > 0) {
    lines.push({
      icon: Icons.alertCircle,
      text: `${plural(runs.errored.length, 'errored run')}${runs.allAuth ? ' · model key' : ''}`,
      tone: 'danger'
    });
  }
  if (summary) {
    if (summary.conflict > 0) lines.push({ icon: Icons.alertCircle, text: `${plural(summary.conflict, 'sync conflict')}`, tone: 'danger' });
    else if (summary.dirty > 0) lines.push({ icon: Icons.edit, text: `${plural(summary.dirty, 'unpublished draft')}`, tone: 'warning' });
    else if (runs.errored.length === 0 && chats > 0 && share !== 0)
      lines.push({ icon: Icons.circleCheck, text: `Healthy · ${plural(chats, 'chat')} today`, tone: 'success' });
    else if (summary.total === 0) lines.push({ icon: Icons.circle, text: 'No resources yet' });
    else if (runs.errored.length === 0) lines.push({ icon: Icons.circleCheck, text: `All ${plural(summary.total, 'resource')} published`, tone: 'success' });
  }

  const toneClass = (tone?: string) =>
    inverse
      ? tone === 'danger'
        ? 'text-danger-border dark:text-danger-text' // closest token to the design's inverse-danger tint (no such token yet)
        : tone === 'warning'
          ? 'text-brand-bright'
          : tone === 'muted'
            ? 'text-inverse-muted'
            : 'text-inverse-foreground'
      : tone === 'danger'
        ? 'text-danger'
        : tone === 'warning'
          ? 'text-warning'
          : tone === 'success'
            ? 'text-success'
            : tone === 'muted'
              ? 'text-ink-3'
              : 'text-ink';
  // Icon color for an untoned line: the design tints the leading line's icon with the role accent.
  const accentIcon = inverse ? 'text-brand-bright' : role === 'canary' ? 'text-primary' : 'text-brand';

  // Contextual second action: review what's ahead → merge page (this env → default);
  // otherwise pull in what's behind → merge page (default → this env).
  const secondary =
    env.isDefault || !defaultEnv || previewUnavailable
      ? null
      : aheadN > 0
        ? { href: `${envBase(env.id)}/merge?target=${defaultEnv.id}`, label: 'Review changes', icon: Icons.merge, primary: true }
        : behindN > 0
          ? { href: `${envBase(defaultEnv.id)}/merge?target=${env.id}`, label: `Sync from ${defaultEnv.name}`, icon: Icons.refresh, primary: false }
          : null;

  const btn =
    'flex h-8 min-w-0 flex-1 basis-[6rem] items-center justify-center gap-1 rounded-button px-2 text-meta font-medium whitespace-nowrap transition-colors';

  return (
    <section
      className={cn(
        'flex min-w-0 flex-col gap-3 rounded-card p-[18px]',
        inverse ? 'bg-inverse text-inverse-foreground' : 'bg-card border-border border'
      )}
    >
      <header className='flex min-w-0 items-center gap-2'>
        {role === 'production' || role === 'canary' || project === undefined ? (
          <RoleIcon className={cn('size-[19px] shrink-0', accentIcon)} />
        ) : (
          <VcsMark project={project} size={19} className={accentIcon} />
        )}
        <Link href={envBase(env.id)} className={cn('flex-1 truncate text-title font-semibold hover:underline', inverse ? 'text-inverse-foreground' : 'text-ink')}>
          {env.name}
        </Link>
        {pill && (
          <span
            className={cn(
              'shrink-0 rounded-full px-[7px] py-px text-caption',
              inverse ? 'bg-inverse-border text-brand-bright' : PILL_CLASS[pill.tone]
            )}
          >
            {pill.label}
          </span>
        )}
      </header>
      <div className={cn('flex min-w-0 items-center gap-1 font-mono text-xs', inverse ? 'text-inverse-muted' : 'text-ink-4')}>
        {env.isProtected && <Icons.lock className='size-3.5 shrink-0' />}
        <span className='truncate'>{env.branchName}</span>
        {env.isProtected && <span className='shrink-0'>· protected</span>}
      </div>

      <ul className='flex flex-col gap-[7px] text-meta'>
        {previewLoading && !env.isDefault && (
          <li>
            <Skeleton.Input active size='small' style={{ width: 160, height: 16 }} />
          </li>
        )}
        {lines.map((l, i) => (
          <li key={l.text} title={l.text} className={cn('flex min-h-[19px] min-w-0 items-center gap-1.5', toneClass(l.tone))}>
            <l.icon className={cn('size-4 shrink-0', !l.tone && i === 0 ? accentIcon : !l.tone || l.tone === 'muted' ? (inverse ? 'text-inverse-muted' : 'text-ink-4') : undefined)} />
            <span className='truncate'>{l.text}</span>
          </li>
        ))}
      </ul>

      <div className='mt-auto flex flex-wrap gap-2'>
        <Link
          href={envBase(env.id)}
          className={cn(btn, inverse ? 'bg-inverse-foreground text-inverse hover:bg-inverse-muted' : 'border-border-strong text-ink hover:bg-surface-subtle border')}
        >
          Open
        </Link>
        {secondary && (
          <Link
            href={secondary.href}
            className={cn(
              btn,
              secondary.primary
                ? 'bg-primary text-primary-foreground hover:bg-primary-hover'
                : 'border-border-strong text-ink hover:bg-surface-subtle border'
            )}
          >
            <secondary.icon className='size-[15px] shrink-0' />
            <span className='truncate'>{secondary.label}</span>
          </Link>
        )}
      </div>
    </section>
  );
}

const PILL_CLASS: Record<string, string> = {
  neutral: 'bg-surface-sunken text-ink-3',
  primary: 'bg-primary-soft text-primary-text',
  brand: 'bg-brand-soft text-brand-text',
  success: 'bg-success-soft text-success-text',
  warning: 'bg-warning-soft text-warning-text',
  danger: 'bg-danger-soft text-danger-text',
  inverse: 'bg-inverse text-inverse-foreground'
};
