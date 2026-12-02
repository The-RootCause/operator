'use client';

import { Icons } from '@/components/icons';
import { BrandIcon, brandTitle } from '@/components/icons/brands';
import { FieldGroup } from '@/components/ui/field';
import { useAppForm } from '@/lib/form';
import { useSaveGithubAppConfig } from '../api/mutations';
import { githubAppConfigQueryOptions } from '../api/queries';
import {
  buildGithubAppConfigPayload,
  createGithubAppConfigFormSchema,
  EMPTY_GITHUB_APP_CONFIG_FORM_VALUES,
  type GithubAppConfigFormValues
} from '../schemas/github-app-config';
import { useQueries, useSuspenseQuery } from '@tanstack/react-query';
import { environmentsQueryOptions } from '@/features/platform/environments/api/queries';
import { Button, Modal, Typography } from 'antd';
import { Callout, Mono } from '@/components/platform/ds';
import { RoleGate } from '@/components/platform/role-gate';
import { projectsQueryOptions } from '@/features/platform/projects/api/queries';
import { DIALOG_STYLES, ModalFooter, ModalTitle } from '@/features/platform/settings/components/modal-title';
import * as React from 'react';
import { toast } from 'sonner';
import type { GithubAppConfigSummary } from '../api/service';

const { Paragraph } = Typography;

/**
 * Settings → GitHub. A dark hero panel (what connecting buys + the repo layout
 * convention + the configure action; once configured, the App ID / key-on-file status sits beside
 * the action — never secret material), and a Projects card showing where each project is versioned. The modal and its
 * privacy rules below are unchanged.
 *
 * Org-admin settings page for a self-hoster's own per-org GitHub App, following
 * `../../sso-config/components/sso-config-view.tsx`'s exact UX contract: a collapsed-by-default
 * status card (never shows secret material, only whether one is configured) plus a "Configure"/
 * "Reconfigure" action. Unlike SSO's inline form, this uses a `Modal` for progressive
 * disclosure — a 3-field, bounded, scoped edit reads as a Modal,
 * not a full Drawer or page. The private key / webhook secret fields must NEVER be pre-filled from
 * a previous save (they're `?`-optional on the PUT DTO specifically so a blank field on reconfigure
 * means "leave unchanged" — see `schemas/github-app-config.ts`); only `appId` (not secret) is safe
 * to pre-fill.
 *
 * `destroyOnHidden` on the `Modal` alone does NOT guarantee this: it only unmounts the `Modal`'s
 * portal content, not `GithubAppConfigModal` itself, which stays mounted in this tree the whole
 * time (only its `open` prop toggles) — so `useAppForm`'s internal field state survived across a
 * close/reopen, and a just-typed real secret silently reappeared pre-filled on the next
 * "Reconfigure" open. Fixed the same way `sso-config-view.tsx` gets its guarantee: a
 * `modalKey` bumped in `openModal()` and passed as `GithubAppConfigModal`'s React `key`, forcing a
 * genuine remount (and thus a fresh `useAppForm` instance) every time the modal opens.
 */
export function GithubAppConfigView({ orgId }: { orgId: string }) {
  const { data: config } = useSuspenseQuery(githubAppConfigQueryOptions(orgId));
  const [modalOpen, setModalOpen] = React.useState(false);
  const [justSaved, setJustSaved] = React.useState(false);
  // `GithubAppConfigModal` (and the `useAppForm` state living inside it) is always mounted in this
  // tree -- only the antd `Modal`'s portal content unmounts/remounts via `destroyOnHidden` when
  // `open` toggles, NOT the React component that owns the form hook. Without this key, typed values
  // from a previous open (e.g. the real private key / webhook secret just entered on "Configure")
  // silently survive in TanStack Form's internal state and reappear pre-filled next time
  // "Reconfigure" is opened -- which contradicts this module's own privacy contract (see
  // header comment). Bumping the key forces a genuine remount, matching the "fresh form every open"
  // guarantee `destroyOnHidden` was already assumed (incorrectly) to provide on its own.
  const [modalKey, setModalKey] = React.useState(0);
  const configured = config.configured;

  function openModal() {
    setJustSaved(false);
    setModalKey((k) => k + 1);
    setModalOpen(true);
  }

  return (
    <div className='flex flex-col gap-[18px]'>
      {/* Hero: dark inverse panel — what connecting buys you on the left, the repo
          layout convention on the right (a schematic of where files land, not this org's data). */}
      <section className='bg-inverse text-inverse-foreground flex flex-col gap-7 rounded-dialog p-7 lg:flex-row lg:items-center'>
        <div className='flex min-w-0 flex-1 flex-col gap-3.5'>
          <h3 className='text-stat font-semibold tracking-tight'>
            {configured ? 'Your GitHub App is connected' : 'Connect your own GitHub App'}
          </h3>
          <div className='text-inverse-muted flex flex-col gap-2.5 text-body-lg'>
            {[
              { icon: Icons.sitemap, text: 'Each environment becomes a real branch' },
              { icon: Icons.pullRequest, text: 'Change requests open as pull requests' },
              { icon: Icons.refresh, text: 'Edits in the repo sync back here' }
            ].map(({ icon: Icon, text }) => (
              <div key={text} className='flex h-[25px] items-center gap-2.5'>
                <Icon size={19} className='text-brand-bright shrink-0' />
                {text}
              </div>
            ))}
          </div>
          <div className='mt-1 flex flex-wrap gap-2.5'>
            {/* Saving is ADMIN+ (`PUT …/github-app-config`); a member isn't offered the form. */}
            <RoleGate orgId={orgId}>
              <button
                type='button'
                onClick={openModal}
                className='bg-card text-ink hover:bg-surface-subtle inline-flex h-10 items-center gap-2 rounded-input px-4 text-body-lg font-semibold disabled:pointer-events-none disabled:opacity-50'
              >
                <Icons.code size={18} />
                {configured ? 'Reconfigure app' : 'Use your own app'}
              </button>
            </RoleGate>
            {configured && (
              <span className='border-inverse-line text-inverse-muted inline-flex h-10 items-center gap-1.5 rounded-input border px-3.5 text-body'>
                App ID <span className='text-inverse-foreground font-mono'>{config.appId}</span>
                {' · '}
                {config.hasPrivateKey ? 'private key set' : 'private key missing'}
                {config.hasWebhookSecret ? ' · webhook secret set' : ''}
              </span>
            )}
          </div>
        </div>
        <div className='bg-inverse-border text-inverse-muted flex w-full shrink-0 flex-col gap-2.5 rounded-tile p-4 font-mono text-xs lg:w-[360px]'>
          <div className='text-inverse-foreground flex items-center gap-1.5'>
            <Icons.projects size={16} /> your-org/your-project
          </div>
          <div className='flex flex-col gap-1.5 pl-[18px]'>
            {[
              ['agents/', '<slug>.yaml'],
              ['tools/', '<slug>.yaml'],
              ['knowledge/', '<slug>.yaml'],
              ['', 'variables.yaml']
            ].map(([dir, file]) => (
              <div key={dir + file}>
                {dir}
                <span className={dir ? 'text-inverse-foreground' : undefined}>{file}</span>
              </div>
            ))}
          </div>
          <div className='mt-1 flex gap-1.5'>
            <span className='bg-inverse-line text-inverse-foreground rounded-tag px-[7px]'>main</span>
            <span className='bg-inverse-line rounded-tag px-[7px]'>staging</span>
            <span className='bg-brand/25 text-brand-bright rounded-tag px-[7px]'>feature/*</span>
          </div>
        </div>
      </section>

      {justSaved && (
        <Callout tone='success' icon={<Icons.circleCheck size={16} />}>
          GitHub App configuration saved. The private key and webhook secret are stored securely and won&apos;t be
          shown again — reopen &quot;Reconfigure app&quot; to replace them.
        </Callout>
      )}

      <React.Suspense fallback={null}>
        <ProjectsRepoCard
          orgId={orgId}
          configured={configured}
          platformDefault={!!config.platformDefaultConfigured}
        />
      </React.Suspense>

      <GithubAppConfigModal
        key={modalKey}
        orgId={orgId}
        config={config}
        open={modalOpen}
        onCancel={() => setModalOpen(false)}
        onSaved={() => {
          setModalOpen(false);
          setJustSaved(true);
        }}
      />
    </div>
  );
}

/**
 * Projects and where they're versioned — real data from `GET /orgs/{orgId}/projects`
 * (`gitProvider` + `githubRepoOwner`/`githubRepoName`) plus each project's environment count.
 * Linking a repo isn't offered here (no such action exists outside project creation), so the
 * design's "Choose repository" button is a static "No repository linked" chip, and commit counts
 * are omitted (no endpoint).
 */
function ProjectsRepoCard({
  orgId,
  configured,
  platformDefault
}: {
  orgId: string;
  configured: boolean;
  platformDefault: boolean;
}) {
  const { data: projects } = useSuspenseQuery(projectsQueryOptions(orgId));
  const envQueries = useQueries({ queries: projects.map((p) => environmentsQueryOptions(p.id)) });
  return (
    <div className='bg-card border-border overflow-hidden rounded-card border'>
      <div className='border-surface-sunken flex items-center justify-between border-b px-5 py-3.5'>
        <div className='text-ink text-sm font-semibold'>Projects</div>
        <div className='text-ink-4 text-meta'>Where each project is versioned</div>
      </div>
      {projects.length === 0 ? (
        <div className='text-ink-4 px-5 py-6 text-body'>No projects yet.</div>
      ) : (
        projects.map((p, i) => {
          const repo = p.githubRepoOwner && p.githubRepoName ? `${p.githubRepoOwner}/${p.githubRepoName}` : null;
          const envCount = envQueries[i]?.data?.length;
          return (
            <div key={p.id} className='border-surface-sunken flex items-center gap-3 border-t px-5 py-3.5 text-body first-of-type:border-t-0'>
              <span className='bg-brand-soft text-brand inline-flex size-8 shrink-0 items-center justify-center rounded-input'>
                <Icons.projects size={18} />
              </span>
              <div className='flex min-w-0 flex-1 flex-col gap-0.5'>
                <div className='text-ink truncate font-semibold'>{p.name}</div>
                <div className='text-ink-4 truncate text-xs'>
                  {repo ? `${brandTitle(p.gitProvider ?? 'GITHUB')} repository` : 'Built-in versioning'}
                  {envCount != null && ` · ${envCount} environment${envCount === 1 ? '' : 's'}`}
                </div>
              </div>
              <Icons.arrowRight size={18} className='text-ink-6 shrink-0' />
              {repo ? (
                <Mono chip>{repo}</Mono>
              ) : (
                <span className='border-border-strong text-ink-5 inline-flex h-[34px] items-center gap-1.5 rounded-button border border-dashed px-3 text-meta'>
                  <Icons.link size={16} />
                  No repository linked
                </span>
              )}
            </div>
          );
        })
      )}
      <div className='border-surface-sunken bg-surface-subtle text-ink-3 flex items-center gap-1.5 border-t px-5 py-2.5 text-xs'>
        <Icons.history size={15} className='text-ink-4 shrink-0' />
        {configured
          ? 'Repositories sync through your own GitHub App.'
          : platformDefault
            ? "Until you add your own app, repositories sync through the platform's default GitHub App."
            : 'GitHub App not configured. Projects use built-in versioning (gitless) or the bundled Gitea.'}
      </div>
    </div>
  );
}

function GithubAppConfigModal({
  orgId,
  config,
  open,
  onCancel,
  onSaved
}: {
  orgId: string;
  config: GithubAppConfigSummary;
  open: boolean;
  onCancel: () => void;
  onSaved: () => void;
}) {
  // `configured: false` means no `org_github_app_configs` row exists yet — this matches
  // `GitHubAppConfigService.upsert`'s own `isCreate = existing.isEmpty()` check exactly,
  // which is what determines whether the backend requires privateKeyPem/webhookSecret.
  const isReconfigure = config.configured;
  const saveConfig = useSaveGithubAppConfig(orgId);
  const schema = React.useMemo(
    () => createGithubAppConfigFormSchema(isReconfigure),
    [isReconfigure]
  );

  const form = useAppForm({
    defaultValues: {
      ...EMPTY_GITHUB_APP_CONFIG_FORM_VALUES,
      // App ID isn't secret — safe (and helpful) to pre-fill on reconfigure. Private key / webhook
      // secret stay blank every time, per this module's header comment.
      appId: config.appId ?? ''
    } satisfies GithubAppConfigFormValues,
    validators: { onSubmit: schema },
    onSubmit: async ({ value }) => {
      await saveConfig.mutateAsync(buildGithubAppConfigPayload(value), {
        onSuccess: () => {
          toast.success('GitHub App configuration saved');
          onSaved();
        },
        onError: () => toast.error("Couldn't save GitHub App configuration. Try again.")
      });
    }
  });

  return (
    <Modal
      styles={DIALOG_STYLES}
      title={
        <ModalTitle
          tone='inverse'
          icon={<BrandIcon provider='GITHUB' size={22} variant='bare' decorative />}
          title={isReconfigure ? 'Reconfigure GitHub App' : 'Use your own GitHub App'}
          description='Credentials from your GitHub App settings page.'
        />
      }
      open={open}
      onCancel={onCancel}
      destroyOnHidden
      width={560}
      footer={
        <ModalFooter hint={isReconfigure ? 'Blank secret fields keep what is on file.' : undefined}>
          <Button onClick={onCancel}>Cancel</Button>
          <Button type='primary' htmlType='submit' form='github-app-config-form' loading={saveConfig.isPending}>
            Save
          </Button>
        </ModalFooter>
      }
    >
      <Paragraph type='secondary' style={{ marginBottom: 16 }}>
        From your GitHub App&apos;s settings page — App ID is shown under &quot;About&quot;,
        generate a new private key under &quot;Private keys&quot;, and set/copy the webhook secret
        under &quot;Webhook&quot;.
      </Paragraph>
      <form
        id='github-app-config-form'
        onSubmit={(e) => {
          e.preventDefault();
          form.handleSubmit();
        }}
      >
        <FieldGroup>
          <form.AppField
            name='appId'
            children={(field) => (
              <field.TextField
                label='App ID'
                required
                inputMode='numeric'
                placeholder='123456'
                description='The numeric ID shown under "About" on your GitHub App settings page.'
              />
            )}
          />
          <form.AppField
            name='privateKeyPem'
            children={(field) => (
              <field.TextareaField
                label='Private key'
                required={!isReconfigure}
                rows={8}
                className='font-mono text-xs'
                placeholder={
                  isReconfigure
                    ? 'Leave blank to keep the existing key'
                    : 'Paste the contents of the .pem file'
                }
                description={
                  isReconfigure
                    ? 'PEM-encoded private key. Leave blank to keep the key already on file.'
                    : 'PEM-encoded private key, generated from the "Private keys" section of your GitHub App settings.'
                }
              />
            )}
          />
          <form.AppField
            name='webhookSecret'
            children={(field) => (
              <field.TextField
                label='Webhook secret'
                type='password'
                required={!isReconfigure}
                autoComplete='off'
                placeholder={
                  isReconfigure
                    ? 'Leave blank to keep the existing secret'
                    : 'Paste the generated webhook secret'
                }
                description={
                  isReconfigure
                    ? 'Leave blank to keep the secret already on file.'
                    : 'The shared secret you set under "Webhook" on your GitHub App settings page — required on first-time setup.'
                }
              />
            )}
          />
        </FieldGroup>
      </form>
    </Modal>
  );
}
