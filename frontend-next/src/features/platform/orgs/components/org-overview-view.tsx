'use client';

import { useQueries, useQuery, useSuspenseQuery } from '@tanstack/react-query';
import Link from 'next/link';
import { Button, Tooltip } from 'antd';
import { Icons } from '@/components/icons';
import type * as React from 'react';
import { IconTile, Mono } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import { useOrgRole } from '@/hooks/use-org-role';
import { projectsQueryOptions } from '@/features/platform/projects/api/queries';
import { CreateProjectDrawerTrigger } from '@/features/platform/projects/components/create-project-drawer';
import { ProjectsGrid } from '@/features/platform/projects/components/projects-list-view';
import { modelConfigsQueryOptions } from '@/features/platform/model-configs/api/queries';
import { ssoConfigQueryOptions } from '@/features/platform/sso-config/api/queries';
import { organizationQueryOptions } from '../api/queries';

/**
 * Organization overview. Header (inverse org tile, name, mono slug/domain, "New project"), then a
 * projects card grid (left) beside "Finish setting up" + "Members" (right).
 *
 * Setup checklist items are all derived from real data: projects exist, any project has a model
 * config, any project has a git repo connected, SSO configured (`GET /orgs/{id}/sso-config`, which
 * is OWNER-only — so the SSO step is only listed for owners; for anyone else its state is unknown,
 * and claiming "not done · Start" was false).
 *
 * There is no members/invite API (a documented gap, infra/CLAUDE.md "Org authorization": members
 * join through SSO JIT, email-domain auto-join or org creation). So "Invite" is shown disabled with
 * that explanation instead of linking to the SSO tab, and the Members card says it lists only you,
 * with your real role, instead of offering a "Manage" link that led nowhere.
 */
export function OrgOverviewView({ orgId, userEmail, userName }: { orgId: string; userEmail?: string; userName?: string }) {
  const { data: org } = useSuspenseQuery(organizationQueryOptions(orgId));
  const { data: projects } = useSuspenseQuery(projectsQueryOptions(orgId));
  const models = useQueries({ queries: projects.map((p) => modelConfigsQueryOptions(p.id)) });
  const access = useOrgRole(orgId);
  const isOwner = access.known && access.isOwner;
  const sso = useQuery({ ...ssoConfigQueryOptions(orgId), retry: false, enabled: isOwner });

  const firstProject = projects[0];
  const steps = [
    { key: 'org', label: 'Create organization', done: true },
    { key: 'project', label: 'Create a project', done: projects.length > 0 },
    {
      key: 'model',
      label: 'Connect a model',
      done: models.some((q) => (q.data?.length ?? 0) > 0),
      href: firstProject ? `/orgs/${orgId}/projects/${firstProject.id}/models` : undefined
    },
    {
      key: 'git',
      label: 'Connect GitHub',
      done: projects.some((p) => !!p.githubRepoOwner && !!p.githubRepoName),
      href: `/orgs/${orgId}/settings?tab=github-app`
    },
    ...(isOwner && !sso.isError
      ? [{ key: 'sso', label: 'Set up single sign-on', done: !!sso.data?.configured, href: `/orgs/${orgId}/settings?tab=sso` }]
      : [])
  ];
  const doneCount = steps.filter((s) => s.done).length;

  return (
    <div className='flex flex-col gap-5'>
      <div className='flex flex-wrap items-end justify-between gap-4'>
        <div className='flex min-w-0 items-center gap-3.5'>
          <IconTile tone='inverse' size={48} className='rounded-card'>
            <Icons.org className='size-[26px]' />
          </IconTile>
          <div className='flex min-w-0 flex-col gap-1.5'>
            <h2 className='text-ink truncate text-display leading-none font-semibold tracking-tight'>{org.name}</h2>
            <Mono className='text-ink-3 text-body'>{org.domain ?? org.slug}</Mono>
          </div>
        </div>
        <div className='flex gap-2'>
          {/* No invite API (documented gap): explain how members join instead of linking somewhere unrelated. */}
          <Tooltip title={INVITE_GAP}>
            <span className='inline-flex cursor-not-allowed'>
              <Button className='gap-1.5' icon={<Icons.user size={17} />} disabled>
                Invite
              </Button>
              <span className='sr-only'>{INVITE_GAP}</span>
            </span>
          </Tooltip>
          <CreateProjectDrawerTrigger orgId={orgId} />
        </div>
      </div>

      <div className='grid grid-cols-1 gap-5 xl:grid-cols-[minmax(0,1fr)_380px]'>
        <ProjectsGrid orgId={orgId} columns={2} title='Projects' />

        <div className='flex flex-col gap-4'>
          {doneCount < steps.length && (
            <OrgCard title='Finish setting up' action={<span className='text-ink-4 text-xs'>{doneCount} of {steps.length}</span>}>
              <div className='flex flex-col px-5 pt-1.5 pb-3.5 text-body'>
                <div className='bg-surface-sunken mt-2 mb-2.5 h-1 overflow-hidden rounded-full'>
                  <div className='bg-primary h-full' style={{ width: `${(doneCount / steps.length) * 100}%` }} />
                </div>
                {steps.map((s) => (
                  <div key={s.key} className={cn('flex items-center gap-2.5 py-[9px]', s.done && 'text-ink-4')}>
                    {s.done ? (
                      <Icons.circleCheck className='text-success size-[19px] shrink-0' />
                    ) : (
                      <Icons.circle className='text-ink-6 size-[19px] shrink-0' />
                    )}
                    <span className={cn('flex-1', s.done ? 'line-through' : 'text-ink')}>{s.label}</span>
                    {!s.done && s.href && (
                      <Link href={s.href} className='text-primary hover:text-primary-hover text-meta'>
                        Start
                      </Link>
                    )}
                  </div>
                ))}
              </div>
            </OrgCard>
          )}

          <OrgCard title='Members'>
            <div className='flex items-center gap-2.5 px-5 py-3.5 text-body'>
              <span className='bg-avatar text-avatar-foreground inline-flex size-[30px] shrink-0 items-center justify-center rounded-full text-caption font-semibold'>
                {initialsOf(userName?.trim() || (userEmail ?? '?').split('@')[0])}
              </span>
              <div className='flex min-w-0 flex-1 flex-col gap-px'>
                <div className='text-ink truncate font-medium'>{userName?.trim() || userEmail?.split('@')[0] || 'You'}</div>
                {userEmail && <div className='text-ink-4 truncate text-xs'>{userEmail}</div>}
              </div>
              <span className='bg-brand-soft text-brand-text rounded-full px-2 py-0.5 text-label'>
                {access.role ? `You · ${access.role.charAt(0)}${access.role.slice(1).toLowerCase()}` : 'You'}
              </span>
            </div>
            <p className='text-ink-4 border-border border-t px-5 py-3 text-xs leading-normal'>
              Only you are listed: member management isn&apos;t available yet. {INVITE_GAP}
            </p>
          </OrgCard>
        </div>
      </div>
    </div>
  );
}

const INVITE_GAP =
  'People join through single sign-on or by signing in with an email on the organization’s domain (Settings → General).';

/** The org overview's right-rail card: 14px/600 title row (14px 20px padding, hairline divider), flush body. */
function OrgCard({ title, action, children }: { title: string; action?: React.ReactNode; children: React.ReactNode }) {
  return (
    <section className='bg-card border-border flex flex-col rounded-card border'>
      <header className='border-border flex items-center justify-between border-b px-5 py-3.5'>
        <h3 className='text-ink text-sm font-semibold'>{title}</h3>
        {action}
      </header>
      {children}
    </section>
  );
}

function initialsOf(s: string) {
  const parts = s.replace(/[._-]/g, ' ').trim().split(/\s+/).filter(Boolean);
  if (parts.length === 0) return '?';
  return (parts.length === 1 ? parts[0].slice(0, 2) : parts[0][0] + parts[1][0]).toUpperCase();
}
