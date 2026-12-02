'use client';

import { Icons } from '@/components/icons';
import { SectionCard } from '@/components/platform/ds';
import { useOrgRole } from '@/hooks/use-org-role';
import { getErrorMessage } from '@/lib/platform-api/errors';
import type { Environment } from '@/types/platform';
import { Alert, Button, Checkbox, Input, Modal } from 'antd';
import { useRouter } from 'next/navigation';
import * as React from 'react';
import { useDeleteEnvironment } from '../api/mutations';
import { forksBlockingDelete } from '../api/service';

/**
 * Danger zone on a non-default environment's overview: deletes the environment and
 * everything scoped to it (`DELETE /api/v1/environments/{envId}`, ADMIN). Typed confirmation — the
 * environment's name — before the request; when other environments were forked from it the
 * backend answers 409 `HAS_FORKS` and the modal lists them and asks for an explicit second
 * confirmation (they keep their content but can't merge with this environment any more).
 */
export function DeleteEnvironmentCard({
  orgId,
  projectId,
  environment
}: {
  orgId: string;
  projectId: string;
  environment: Environment;
}) {
  const router = useRouter();
  const role = useOrgRole(orgId);
  const [open, setOpen] = React.useState(false);
  const [typed, setTyped] = React.useState('');
  const [confirmForks, setConfirmForks] = React.useState(false);
  const del = useDeleteEnvironment(projectId, environment.id);
  const forks = forksBlockingDelete(del.error);
  const otherError = del.error && !forks ? getErrorMessage(del.error, "Couldn't delete the environment.") : null;
  const nameMatches = typed.trim() === environment.name;

  function close() {
    setOpen(false);
    setTyped('');
    setConfirmForks(false);
    del.reset();
  }

  function submit() {
    if (!nameMatches || (forks && !confirmForks)) return;
    del.mutate(!!forks && confirmForks, {
      onSuccess: () => {
        setOpen(false);
        router.push(`/orgs/${orgId}/projects/${projectId}`);
      }
    });
  }

  return (
    <SectionCard title='Danger zone' description='Irreversible actions for this environment.'>
      <div className='flex flex-wrap items-center justify-between gap-3'>
        <div className='flex min-w-0 flex-col gap-0.5'>
          <div className='text-ink text-body font-medium'>Delete this environment</div>
          <div className='text-ink-4 text-meta'>
            Removes {environment.name}&apos;s agents, tools, knowledge bases (and their vectors), variables, webhooks, traffic
            splits and conversations. Its git branch, if any, is left untouched.
          </div>
        </div>
        <Button
          danger
          className='gap-1.5'
          icon={<Icons.trash size={17} />}
          disabled={!role.can('ADMIN')}
          title={role.reason('ADMIN')}
          onClick={() => setOpen(true)}
        >
          Delete environment
        </Button>
      </div>

      <Modal
        open={open}
        title={`Delete ${environment.name}?`}
        onCancel={close}
        okText='Delete environment'
        okButtonProps={{ danger: true, disabled: !nameMatches || (!!forks && !confirmForks), loading: del.isPending }}
        onOk={submit}
        destroyOnHidden
      >
        <div className='flex flex-col gap-3'>
          <p className='text-ink-3 text-body'>
            This permanently deletes everything in <span className='text-ink font-medium'>{environment.name}</span>. It
            can&apos;t be undone.
          </p>
          {forks && (
            <Alert
              type='warning'
              showIcon
              message={`${forks.length === 1 ? '1 environment was' : `${forks.length} environments were`} forked from ${environment.name}`}
              description={
                <div className='flex flex-col gap-2'>
                  <ul className='list-disc pl-5'>
                    {forks.map((f) => (
                      <li key={f.id}>
                        {f.name} <span className='text-ink-4 font-mono text-meta'>{f.branchName}</span>
                      </li>
                    ))}
                  </ul>
                  <span>They keep their content, but can no longer merge with {environment.name}.</span>
                  <Checkbox checked={confirmForks} onChange={(e) => setConfirmForks(e.target.checked)}>
                    Delete it anyway
                  </Checkbox>
                </div>
              }
            />
          )}
          {otherError && <Alert type='error' showIcon message={otherError} />}
          <div className='text-ink-3 flex flex-col gap-1.5 text-body'>
            <label htmlFor='delete-environment-confirm'>
              Type <span className='text-ink font-mono'>{environment.name}</span> to confirm
            </label>
            <Input
              id='delete-environment-confirm'
              autoFocus
              value={typed}
              onChange={(e) => setTyped(e.target.value)}
              onPressEnter={submit}
              aria-label='Environment name'
            />
          </div>
        </div>
      </Modal>
    </SectionCard>
  );
}
