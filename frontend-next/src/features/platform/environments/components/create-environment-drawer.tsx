'use client';

import { Icons } from '@/components/icons';
import { IconTile } from '@/components/platform/ds';
import { cn } from '@/lib/utils';
import { getErrorMessage, getFieldError } from '@/lib/platform-api/errors';
import { agentsQueryOptions } from '@/features/platform/agents/api/queries';
import { toolsQueryOptions } from '@/features/platform/tools/api/queries';
import { environmentKnowledgeBaseQueryOptions } from '@/features/platform/knowledge-bases/api/queries';
import { webhooksQueryOptions } from '@/features/platform/webhooks/api/queries';
import { functionsQueryOptions } from '@/features/platform/functions/api/queries';
import { skillsQueryOptions } from '@/features/platform/skills/api/queries';
import { environmentVariablesQueryOptions } from '@/features/platform/environment-variables/api/queries';
import { plural } from '@/features/platform/projects/lib/relative-time';
import { useCreateEnvironment } from '../api/mutations';
import { suggestBranchName } from '../lib/pipeline';
import { createEnvironmentSchema, createGitEnvironmentSchema } from '../schemas/environment';
import { useIsGitlessProject } from '@/hooks/use-is-gitless-project';
import { useQuery } from '@tanstack/react-query';
import { Button, Input, Modal } from 'antd';
import { useParams, useRouter } from 'next/navigation';
import { useState, type ReactNode } from 'react';
import { toast } from 'sonner';
import { RoleGate } from '@/components/platform/role-gate';
import { VcsMark } from '@/components/icons/type-icons';
import { usePlatformScope } from '@/components/layout/use-platform-scope';

/**
 * Fork dialog — one `Modal` (`width={560}`) for both "New environment" and "Fork <env>"
 * (filename kept from before the Drawer→Modal pass, see `features/platform/CLAUDE.md`). Same three
 * fields and the same `createEnvironmentSchema` / `POST /projects/{projectId}/environments` call as
 * before (`forkFromEnvironmentId` set when forking): Name; Branch — auto-generated from the name
 * (`suggestBranchName`, `feature-refunds` → `feature/refunds`) until the user edits it; and write
 * mode as two option cards (Direct = `DIRECT`, Reviewed = `PULL_REQUEST`).
 *
 * When forking, a summary strip counts what gets copied, from the source environment's real
 * agents/tools/knowledge base/functions/skills/variables lists. A successful fork switches to the new environment
 * ("Fork and switch"); a plain create stays on the current page like before.
 *
 * Exported controlled shape `{projectId, open, onOpenChange, forkFrom?}` is unchanged.
 */
export function CreateEnvironmentDrawer({
  projectId,
  open,
  onOpenChange,
  forkFrom
}: {
  projectId: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  forkFrom?: { id: string; name: string };
}) {
  const createEnvironment = useCreateEnvironment(projectId);
  const { navProject } = usePlatformScope();
  const router = useRouter();
  const params = useParams<{ orgId?: string }>();
  const isFork = !!forkFrom;
  // A gitless project has no branches: no Branch field, no branch copy; the backend names it.
  const isGitless = useIsGitlessProject(projectId) === true;

  const [name, setName] = useState('');
  const [branchName, setBranchName] = useState('');
  const [branchEdited, setBranchEdited] = useState(false);
  const [writeMode, setWriteMode] = useState<'DIRECT' | 'PULL_REQUEST'>('DIRECT');
  const [errors, setErrors] = useState<{ name?: string; branchName?: string }>({});

  // Reset after the close animation so the next open starts blank.
  function reset() {
    setName('');
    setBranchName('');
    setBranchEdited(false);
    setWriteMode('DIRECT');
    setErrors({});
  }

  const sourceId = open && forkFrom ? forkFrom.id : '';
  const agents = useQuery({ ...agentsQueryOptions(sourceId), enabled: !!sourceId });
  const tools = useQuery({ ...toolsQueryOptions(sourceId), enabled: !!sourceId });
  const kb = useQuery({ ...environmentKnowledgeBaseQueryOptions(sourceId), enabled: !!sourceId, retry: false });
  const functions = useQuery({ ...functionsQueryOptions(sourceId), enabled: !!sourceId, retry: false });
  // 404 = no skills library on this backend: just not counted.
  const skills = useQuery({ ...skillsQueryOptions(sourceId), enabled: !!sourceId });
  const vars = useQuery({ ...environmentVariablesQueryOptions(sourceId), enabled: !!sourceId });
  const webhooks = useQuery({ ...webhooksQueryOptions(sourceId), enabled: !!sourceId, retry: false });

  const copyParts = [
    agents.data && plural(agents.data.length, 'agent'),
    tools.data && plural(tools.data.length, 'tool'),
    kb.isSuccess && kb.data ? '1 knowledge base' : null,
    functions.data && functions.data.length > 0 ? plural(functions.data.length, 'function') : null,
    skills.data && skills.data.length > 0 ? plural(skills.data.length, 'skill') : null,
    vars.data && plural(vars.data.length, 'variable'),
    // Copied switched off (EnvironmentForkService.copyEnvironmentSettings): a fork must not start
    // delivering events to the parent's receivers until someone turns them on.
    webhooks.data && webhooks.data.length > 0 ? `${plural(webhooks.data.length, 'webhook')} (switched off)` : null
  ].filter(Boolean);
  const secretCount = (vars.data ?? []).filter((v) => v.isSecret).length;

  function submit() {
    const schema = isGitless ? createEnvironmentSchema : createGitEnvironmentSchema;
    const parsed = schema.safeParse({ name: name.trim(), branchName: isGitless ? '' : branchName.trim(), writeMode });
    if (!parsed.success) {
      const fieldErrors = parsed.error.flatten().fieldErrors;
      setErrors({ name: fieldErrors.name?.[0], branchName: fieldErrors.branchName?.[0] });
      return;
    }
    setErrors({});
    const { branchName: branch, ...rest } = parsed.data;
    createEnvironment.mutate(
      { ...rest, ...(isGitless ? {} : { branchName: branch }), forkFromEnvironmentId: forkFrom?.id },
      {
        onSuccess: (env) => {
          toast.success(isFork ? `Forked ${forkFrom.name} into ${env.name}` : 'Environment created');
          onOpenChange(false);
          if (isFork && params.orgId && env?.id) {
            router.push(`/orgs/${params.orgId}/projects/${projectId}/env/${env.id}`);
          }
        },
        onError: (error) => {
          // 409 duplicate branch / 400 blank field → `{field, message}`: show it inline.
          const fieldError = getFieldError(error);
          if (fieldError?.field === 'branchName' || fieldError?.field === 'name') {
            setErrors({ [fieldError.field]: fieldError.message });
            return;
          }
          toast.error(getErrorMessage(error, "Couldn't create environment. Try again."));
        }
      }
    );
  }

  return (
    <Modal
      title={null}
      width={560}
      centered
      open={open}
      onCancel={() => onOpenChange(false)}
      destroyOnHidden
      afterClose={reset}
      footer={null}
      styles={{ container: { padding: 0, overflow: 'hidden' } }}
    >
      <div className='flex items-start gap-3.5 px-6 pt-[22px] pr-12'>
        <IconTile tone='brand' size={40} className='rounded-tile'>
          <VcsMark project={navProject} size={22} />
        </IconTile>
        <div className='flex flex-col gap-1'>
          <h3 className='text-ink text-xl font-semibold tracking-snug'>{isFork ? `Fork ${forkFrom.name}` : 'New environment'}</h3>
          <p className='text-ink-3 text-body'>
            {isFork
              ? `Copies every agent, tool, knowledge base, function, skill, variable and webhook into a new ${isGitless ? 'environment' : 'branch'} you can change safely.`
              : isGitless
                ? 'An empty environment you can change safely and merge later.'
                : 'An empty environment on its own branch. Environments map 1:1 to a branch.'}
          </p>
        </div>
      </div>

      <form
        className='flex flex-col gap-4 px-6 py-5'
        onSubmit={(e) => {
          e.preventDefault();
          submit();
        }}
      >
        <label className='flex flex-col gap-1.5'>
          <span className='text-ink text-body font-medium'>Name</span>
          <Input
            autoFocus
            size='large'
            onPressEnter={submit}
            value={name}
            placeholder='feature-refunds'
            className='!h-10 !text-sm'
            status={errors.name ? 'error' : undefined}
            onChange={(e) => {
              setName(e.target.value);
              if (!branchEdited) setBranchName(suggestBranchName(e.target.value));
            }}
          />
          {errors.name && <span className='text-danger-text text-xs'>{errors.name}</span>}
        </label>

        {!isGitless && (
          <label className='flex flex-col gap-1.5'>
            <span className='text-ink text-body font-medium'>Branch</span>
            <Input
              size='large'
              value={branchName}
              placeholder='feature/refunds'
              onPressEnter={submit}
              className='!h-10 font-mono !text-body'
              status={errors.branchName ? 'error' : undefined}
              prefix={<Icons.gitFork className='text-brand mr-1 size-[17px]' />}
              onChange={(e) => {
                setBranchName(e.target.value);
                setBranchEdited(true);
              }}
            />
            <span className={cn('text-xs', errors.branchName ? 'text-danger-text' : 'text-ink-4')}>
              {errors.branchName ?? 'Generated from the name. Edit it if you need to.'}
            </span>
          </label>
        )}

        <div className='flex flex-col gap-2'>
          <span className='text-ink text-body font-medium'>How edits are saved</span>
          <div className='grid grid-cols-2 gap-2.5'>
            <ModeCard
              active={writeMode === 'DIRECT'}
              onClick={() => setWriteMode('DIRECT')}
              icon={<Icons.bolt className='size-5' />}
              title='Direct'
              hint='Each save is committed right away.'
            />
            <ModeCard
              active={writeMode === 'PULL_REQUEST'}
              onClick={() => setWriteMode('PULL_REQUEST')}
              icon={<Icons.edit className='size-5' />}
              title='Reviewed'
              hint='Edits open a merge request first.'
            />
          </div>
        </div>

        {isFork && (
          <div className='bg-surface-sunken text-ink-2 flex items-center gap-2.5 rounded-input px-3 py-2.5 text-meta'>
            <Icons.database className='text-ink-4 size-[18px] shrink-0' />
            <span>
              {copyParts.length > 0 ? `Copies ${copyParts.join(', ')}. ` : 'Copies everything in this environment. '}
              {secretCount > 0 &&
                `${secretCount === 1 ? 'The secret is' : `All ${secretCount} secrets are`} declared without ${secretCount === 1 ? 'its value' : 'their values'} — set ${secretCount === 1 ? 'it' : 'them'} in the fork. `}
              Knowledge bases start un-indexed — reindex them in the fork. Gets no traffic until you add a split.
            </span>
          </div>
        )}
      </form>

      <div className='border-border bg-surface-subtle flex justify-end gap-2 border-t px-6 py-3.5'>
        <Button className='!h-9' onClick={() => onOpenChange(false)}>
          Cancel
        </Button>
        <Button
          type='primary'
          className='!h-9 gap-1.5 rounded-button !px-4 text-body'
          icon={<Icons.gitFork size={17} />}
          loading={createEnvironment.isPending}
          onClick={submit}
        >
          {isFork ? 'Fork and switch' : 'Create environment'}
        </Button>
      </div>
    </Modal>
  );
}

function ModeCard({
  active,
  onClick,
  icon,
  title,
  hint
}: {
  active: boolean;
  onClick: () => void;
  icon: ReactNode;
  title: string;
  hint: string;
}) {
  return (
    <button
      type='button'
      onClick={onClick}
      aria-pressed={active}
      className={cn(
        'flex items-start gap-2.5 rounded-tile p-3 text-left transition-colors',
        active
          ? 'border-primary bg-primary-softer border-(length:--border-width-thick)'
          : 'border-border-strong hover:border-ink-6 bg-card m-px border'
      )}
    >
      <span className={cn('shrink-0', active ? 'text-primary' : 'text-ink-4')}>{icon}</span>
      <span className='flex flex-col gap-0.5'>
        <span className='text-ink text-body font-semibold'>{title}</span>
        <span className='text-ink-3 text-xs leading-snug'>{hint}</span>
      </span>
    </button>
  );
}

export function CreateEnvironmentDrawerTrigger({ projectId }: { projectId: string }) {
  const [open, setOpen] = useState(false);

  return (
    <>
      {/* ADMIN-only on the backend (infra/CLAUDE.md "Org authorization"): disabled with the reason for members. */}
      <RoleGate>
        <Button className='gap-1.5' type='primary' icon={<Icons.gitFork size={17} />} onClick={() => setOpen(true)}>
          New environment
        </Button>
      </RoleGate>
      <CreateEnvironmentDrawer projectId={projectId} open={open} onOpenChange={setOpen} />
    </>
  );
}

/** "Fork" button wired to the same dialog with `forkFrom` set (environment overview header). */
export function ForkEnvironmentDrawerTrigger({
  projectId,
  sourceEnvironment
}: {
  projectId: string;
  sourceEnvironment: { id: string; name: string };
}) {
  const [open, setOpen] = useState(false);

  return (
    <>
      {/* ADMIN-only on the backend (infra/CLAUDE.md "Org authorization"): disabled with the reason for members. */}
      <RoleGate>
        <Button className='gap-1.5' icon={<Icons.gitFork size={17} />} onClick={() => setOpen(true)}>
          Fork
        </Button>
      </RoleGate>
      <CreateEnvironmentDrawer projectId={projectId} open={open} onOpenChange={setOpen} forkFrom={sourceEnvironment} />
    </>
  );
}
