'use client';

// Organization settings. One route, `?tab=` (nuqs) selects the section —
// linkable, so a bookmark lands on the right section. Layout: a 220px
// grouped left sub-nav (Organization · Security · Integrations) flush against the app sidebar, and
// each section's own 30px title/description/action header on the right. The Audit log section
// is full-bleed without the sub-nav — the design gives it the whole width plus a 400px
// detail panel; the app sidebar's Settings entry leads back to the other sections. Sections render the same components
// as before (`ApiKeysTable`/`SsoConfigView`/`GithubAppConfigView`/`AuditLogTable`); the org-domain
// card moved from "always on top" into its own General section. `SsoConfigView` is the three-step setup. The design's Members and observability entries
// have no backing endpoints and are omitted.

import { Icons } from '@/components/icons';
import { ForbiddenState, QueryBoundary } from '@/components/platform/states';
import { useOrgRole } from '@/hooks/use-org-role';
import { ApiKeysTable } from '@/features/platform/api-keys/components/api-keys-table';
import { CreateApiKeyDrawerTrigger } from '@/features/platform/api-keys/components/create-api-key-drawer';
import { AuditLogTable } from '@/features/platform/audit-log/components/audit-log-table';
import { githubAppConfigQueryOptions } from '@/features/platform/github-app-config/api/queries';
import { GithubAppConfigView } from '@/features/platform/github-app-config/components/github-app-config-view';
import { organizationQueryOptions } from '@/features/platform/orgs/api/queries';
import { OrgDomainSettingsCard } from '@/features/platform/orgs/components/org-domain-settings-card';
import { ssoConfigQueryOptions } from '@/features/platform/sso-config/api/queries';
import { SsoConfigView, SsoStatusPill } from '@/features/platform/sso-config/components/sso-config-view';
import { cn } from '@/lib/utils';
import { useQuery, useSuspenseQuery } from '@tanstack/react-query';
import { Skeleton } from 'antd';
import { parseAsStringEnum, useQueryState } from 'nuqs';
import * as React from 'react';

const TABS = ['general', 'api-keys', 'sso', 'audit-log', 'github-app'] as const;
type SettingsTab = (typeof TABS)[number];

const NAV: { group: string; items: { key: SettingsTab; label: string; icon: keyof typeof Icons }[] }[] = [
  {
    group: 'Organization',
    items: [
      { key: 'general', label: 'General', icon: 'adjustments' },
      { key: 'api-keys', label: 'API keys', icon: 'apiKeys' }
    ]
  },
  {
    group: 'Security',
    items: [
      { key: 'sso', label: 'Single sign-on', icon: 'sso' },
      { key: 'audit-log', label: 'Audit log', icon: 'history' }
    ]
  },
  { group: 'Integrations', items: [{ key: 'github-app', label: 'GitHub', icon: 'code' }] }
];

const HEADERS: Record<SettingsTab, { title: string; description: string }> = {
  general: { title: 'General', description: 'Organization identity and email-domain auto-join.' },
  'api-keys': {
    title: 'API keys',
    description: 'Provider keys your models use, and platform keys for calling the public API.'
  },
  sso: { title: 'Single sign-on', description: "Let members sign in with your company's identity provider." },
  'audit-log': { title: 'Audit log', description: 'Every change in this organization, who made it and what it touched.' },
  'github-app': {
    title: 'GitHub',
    description: 'Store each project in a repository and review changes as pull requests.'
  }
};

export function SettingsView({ orgId }: { orgId: string }) {
  const { data: org } = useQuery(organizationQueryOptions(orgId));
  // Backend matrix (infra/CLAUDE.md "Org authorization"): API keys need ADMIN, SSO config (GET
  // too) needs OWNER. A role below that gets an explicit "needs admin/owner" state — the sections
  // aren't even mounted, so their GETs never 403.
  const access = useOrgRole(orgId);
  const canSeeKeys = access.can('ADMIN');
  const canSeeSso = access.can('OWNER');
  // Members land on General (the API keys default would only show them a "needs admin" state).
  const [tab, setTab] = useQueryState(
    'tab',
    parseAsStringEnum<SettingsTab>([...TABS]).withDefault(canSeeKeys ? 'api-keys' : 'general')
  );
  const header = HEADERS[tab];

  if (tab === 'audit-log') {
    return (
      <QueryBoundary fallback={<Skeleton active paragraph={{ rows: 6 }} />} resetKeys={[orgId]}>
        <AuditLogTable
          orgId={orgId}
          title={header.title}
          description={`Every change in ${org?.name ?? 'this organization'}, who made it and what it touched.`}
        />
      </QueryBoundary>
    );
  }

  return (
    // Cancel PageContainer's gutters: the sub-nav sits 24px from the app sidebar
    // (`padding:28px 12px 28px 24px`), and the content column gets `28px 32px 28px 16px`.
    <div className='-mx-4 -mt-6 -mb-8 flex min-h-0 flex-1 md:-mx-8 md:-mt-7'>
      <nav className='text-ink-2 hidden w-[220px] shrink-0 flex-col gap-0.5 py-7 pr-3 pl-6 text-body lg:flex'>
        {NAV.map((g, gi) => (
          <React.Fragment key={g.group}>
            <div className={cn('ap-eyebrow px-2.5', gi === 0 ? 'pb-2.5' : 'pt-3.5 pb-1.5')}>{g.group}</div>
            {g.items.map((it) => {
              const Icon = Icons[it.icon];
              const active = tab === it.key;
              return (
                <button
                  key={it.key}
                  type='button'
                  onClick={() => void setTab(it.key)}
                  className={cn(
                    'flex h-9 items-center gap-2 rounded-nav px-2.5 text-left transition-colors',
                    active ? 'bg-card text-ink shadow-nav-active font-medium' : 'hover:bg-hover-wash hover:text-ink'
                  )}
                >
                  <Icon size={17} className={active ? 'text-primary' : undefined} />
                  {it.label}
                </button>
              );
            })}
          </React.Fragment>
        ))}
      </nav>

      <div className='flex min-w-0 flex-1 flex-col gap-[18px] px-4 pt-6 pb-8 md:pt-7 md:pr-8 lg:pl-4'>
        {/* < lg: the sub-nav above is hidden — the same sections as a scrollable tab strip. */}
        <div role='tablist' aria-label='Settings sections' className='-mx-4 -mt-2 flex gap-1 overflow-x-auto px-4 pb-1 md:-mr-8 md:pr-8 lg:hidden'>
          {NAV.flatMap((g) => g.items).map((it) => {
            const Icon = Icons[it.icon];
            const active = tab === it.key;
            return (
              <button
                key={it.key}
                type='button'
                role='tab'
                aria-selected={active}
                onClick={() => void setTab(it.key)}
                className={cn(
                  'text-ink-2 flex h-8 shrink-0 items-center gap-1.5 rounded-nav px-2.5 text-body whitespace-nowrap transition-colors',
                  active ? 'bg-card text-ink shadow-nav-active font-medium' : 'hover:bg-hover-wash hover:text-ink'
                )}
              >
                <Icon size={16} className={active ? 'text-primary' : undefined} />
                {it.label}
              </button>
            );
          })}
        </div>
        <div className='flex flex-wrap items-end justify-between gap-x-4 gap-y-3'>
          <div className='flex min-w-0 flex-col gap-2'>
            <h2 className='text-ink text-3xl leading-none font-semibold tracking-tight'>{header.title}</h2>
            <div className='text-ink-3 text-body'>{header.description}</div>
          </div>
          {tab === 'api-keys' && canSeeKeys && (
            <div className='shrink-0'>
              <CreateApiKeyDrawerTrigger orgId={orgId} />
            </div>
          )}
          {tab === 'sso' && canSeeSso && (
            <div className='shrink-0'>
              <SsoStatusPill orgId={orgId} />
            </div>
          )}
        </div>

        {tab === 'general' && (
          <QueryBoundary fallback={<Skeleton active paragraph={{ rows: 2 }} />} resetKeys={[orgId]}>
            <OrgDomainSettingsSection orgId={orgId} />
          </QueryBoundary>
        )}
        {tab === 'api-keys' && (
          <div className='flex flex-col gap-5'>
            {canSeeKeys ? (
              <QueryBoundary fallback={<Skeleton active paragraph={{ rows: 4 }} />} forbiddenWhat='API keys' resetKeys={[orgId]}>
                <ApiKeysTable orgId={orgId} />
              </QueryBoundary>
            ) : (
              <SettingsForbidden what='API keys' />
            )}
            <div className='grid gap-4 md:grid-cols-2'>
              <SsoStatusCard orgId={orgId} onOpen={() => void setTab('sso')} />
              <GithubStatusCard orgId={orgId} onOpen={() => void setTab('github-app')} />
            </div>
          </div>
        )}
        {tab === 'sso' && (
          canSeeSso ? (
            <QueryBoundary
              fallback={<Skeleton active paragraph={{ rows: 3 }} />}
              forbiddenRole='OWNER'
              forbiddenWhat='Single sign-on settings'
              resetKeys={[orgId]}
            >
              <SsoConfigView orgId={orgId} />
            </QueryBoundary>
          ) : (
            <SettingsForbidden requiredRole='OWNER' what='Single sign-on settings' />
          )
        )}
        {tab === 'github-app' && (
          <QueryBoundary fallback={<Skeleton active paragraph={{ rows: 3 }} />} resetKeys={[orgId]}>
            <GithubAppConfigView orgId={orgId} />
          </QueryBoundary>
        )}
      </div>
    </div>
  );
}

/** Two status cards under the key table: 40px tinted tile, 14px title, body, link. */
function IntegrationCard({
  icon,
  tone,
  title,
  body,
  cta,
  onClick
}: {
  icon: React.ReactNode;
  tone: 'brand' | 'primary' | 'success';
  title: string;
  body: string;
  cta?: string;
  onClick?: () => void;
}) {
  const tile = {
    brand: 'bg-brand-soft text-brand',
    primary: 'bg-primary-soft text-primary',
    success: 'bg-success-soft text-success'
  }[tone];
  return (
    <div className='bg-card border-border flex items-start gap-3.5 rounded-card border px-5 py-[18px]'>
      <span className={cn('inline-flex size-10 shrink-0 items-center justify-center rounded-tile', tile)}>{icon}</span>
      <div className='flex min-w-0 flex-1 flex-col items-start gap-1.5'>
        <div className='text-ink text-sm font-semibold'>{title}</div>
        <p className='text-ink-3 text-meta leading-normal'>{body}</p>
        {cta && onClick && (
          <button type='button' onClick={onClick} className='text-primary hover:text-primary-hover text-body font-medium'>
            {cta}
          </button>
        )}
      </div>
    </div>
  );
}

/** Real status from `GET /orgs/{orgId}/sso-config` (`configured` + `ssoMode`). */
function SsoStatusCard({ orgId, onOpen }: { orgId: string; onOpen: () => void }) {
  // SSO config is OWNER-only (GET included). For anyone else the status is unknown, never "off".
  const isOwner = useOrgRole(orgId).can('OWNER');
  const { data, isError } = useQuery({ ...ssoConfigQueryOptions(orgId), enabled: isOwner });
  if (!isOwner || isError) {
    return (
      <IntegrationCard
        icon={<Icons.sso size={22} />}
        tone='primary'
        title='Single sign-on'
        body='Only organization owners can view or change single sign-on.'
      />
    );
  }
  const on = !!data?.configured;
  return (
    <IntegrationCard
      icon={<Icons.sso size={22} />}
      tone={on ? 'success' : 'brand'}
      title={on ? 'Single sign-on is on' : 'Single sign-on is off'}
      body={
        on
          ? `Members sign in through your identity provider${data?.ssoMode ? ` (${data.ssoMode.toLowerCase()})` : ''}.`
          : 'Connect an identity provider so members sign in with their work account.'
      }
      cta={on ? 'Manage single sign-on' : 'Set up single sign-on'}
      onClick={onOpen}
    />
  );
}

/** Real status from `GET /orgs/{orgId}/github-app-config` (configured own app vs. platform default). */
function GithubStatusCard({ orgId, onOpen }: { orgId: string; onOpen: () => void }) {
  const { data } = useQuery(githubAppConfigQueryOptions(orgId));
  const configured = !!data?.configured;
  const platformDefault = !!data?.platformDefaultConfigured;
  return (
    <IntegrationCard
      icon={<Icons.code size={22} />}
      tone={configured ? 'success' : 'primary'}
      title={
        configured
          ? 'Own GitHub App connected'
          : platformDefault
            ? 'Using the platform GitHub App'
            : 'GitHub App not configured'
      }
      body={
        configured
          ? `Repos sync through your app (ID ${data?.appId}).`
          : platformDefault
            ? 'Add your own GitHub App to back each project with a repository you control and review changes as pull requests.'
            : 'Projects use built-in versioning (gitless). Add a GitHub App to back projects with GitHub repositories.'
      }
      cta={configured ? 'Manage GitHub App' : 'Set up GitHub App'}
      onClick={onOpen}
    />
  );
}

/** A section the caller's org role can't open — explicit, instead of a skeleton or a fake "off". */
function SettingsForbidden({ requiredRole = 'ADMIN', what }: { requiredRole?: 'ADMIN' | 'OWNER'; what: string }) {
  return (
    <div className='bg-card border-border rounded-card border'>
      <ForbiddenState requiredRole={requiredRole} what={what} compact />
    </div>
  );
}

function OrgDomainSettingsSection({ orgId }: { orgId: string }) {
  const { data: organization } = useSuspenseQuery(organizationQueryOptions(orgId));
  return <OrgDomainSettingsCard orgId={orgId} organization={organization} />;
}
