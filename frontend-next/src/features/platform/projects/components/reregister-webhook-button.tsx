'use client';

import { Button } from 'antd';
import { toast } from 'sonner';
import { Icons } from '@/components/icons';
import { RoleGate } from '@/components/platform/role-gate';
import { mutationErrorMessage } from '@/lib/platform-api/errors';
import type { Project } from '@/types/platform';
import { useReregisterGitWebhook } from '../api/mutations';
import { supportsWebhookReregistration } from '../lib/git-webhook';

/**
 * "Re-register webhook" (`POST /api/v1/projects/{projectId}/git-webhook`): idempotently (re)creates
 * the push webhook on the project's Gitea/GitLab repo, so pushes made outside the app resync the
 * environments. Hidden for GitHub/gitless projects and for non-admins; the outcome is a toast.
 */
export function ReregisterWebhookButton({ orgId, project }: { orgId: string; project: Project }) {
  const reregister = useReregisterGitWebhook(project.id);
  if (!supportsWebhookReregistration(project)) return null;

  return (
    <RoleGate orgId={orgId} mode='hide'>
      <Button
        className='gap-1.5 px-3'
        icon={<Icons.webhook size={17} />}
        loading={reregister.isPending}
        onClick={() =>
          reregister.mutate(undefined, {
            onSuccess: (result) => {
              if (result.registered) {
                toast.success(result.message || 'Push webhook registered', {
                  description: result.url ?? undefined
                });
              } else {
                toast.error(result.message || "Couldn't register the push webhook.");
              }
            },
            onError: (err) =>
              toast.error(
                mutationErrorMessage(err, "Couldn't register the push webhook. Try again.")
              )
          })
        }
      >
        Re-register webhook
      </Button>
    </RoleGate>
  );
}
