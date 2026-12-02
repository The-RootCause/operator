'use client';

import { Icons } from '@/components/icons';
import { Button } from 'antd';
import Link from 'next/link';
import { useQuery } from '@tanstack/react-query';
import { projectQueryOptions } from '@/features/platform/projects/api/queries';

export function AddModelConfigButton({ orgId, projectId }: { orgId: string; projectId: string }) {
  return (
    <Link href={`/orgs/${orgId}/projects/${projectId}/models/new`}>
      <Button type='primary' className='rounded-button' icon={<Icons.add size={17} />}>
        Add model
      </Button>
    </Link>
  );
}

/** Page description naming the project (e.g. "Shared by every environment in Support Bot."). */
export function ModelsPageDescription({ projectId }: { projectId: string }) {
  const { data: project } = useQuery(projectQueryOptions(projectId));
  return <>Shared by every environment in {project?.name ?? 'this project'}. Test a connection from its editor.</>;
}
