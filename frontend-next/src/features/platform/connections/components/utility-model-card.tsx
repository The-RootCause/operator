'use client';

// "Utility model" row on Models & data: which chat model platform helper calls use (transcript
// translation, contextual query rewrite). Automatic = the project's cheapest non-reasoning chat
// model; an admin can pin one explicitly (docs/transcript-translation.md "Utility model").

import { useQuery } from '@tanstack/react-query';
import { Select } from 'antd';
import { toast } from 'sonner';
import { Icons } from '@/components/icons';
import { RoleGate } from '@/components/platform/role-gate';
import { agentModelOptionsQueryOptions } from '@/features/platform/agents/api/queries';
import { useSetUtilityModel, utilityModelQueryOptions } from '../api/utility-model';

export function UtilityModelCard({ orgId, projectId }: { orgId: string; projectId: string }) {
  const { data: view } = useQuery(utilityModelQueryOptions(projectId));
  const { data: chatModels } = useQuery(agentModelOptionsQueryOptions(projectId));
  const save = useSetUtilityModel(projectId);
  if (!chatModels || chatModels.length === 0) return null;

  const effective = view?.effectiveModelName
    ? `${view.automatic ? 'Automatic: ' : ''}${view.effectiveModelName}`
    : 'No usable chat model';

  return (
    <div className='bg-card border-border flex flex-col gap-3 rounded-card border px-[18px] py-3.5 md:flex-row md:items-center'>
      <div className='flex min-w-0 flex-1 items-start gap-2.5'>
        <Icons.translate size={18} className='text-ink-4 mt-0.5 shrink-0' />
        <div className='flex min-w-0 flex-col gap-0.5'>
          <span className='text-ink text-body font-medium'>Utility model</span>
          <span className='text-ink-4 text-xs leading-normal'>
            Used for transcript translation and search-query rewriting. Automatic picks the cheapest chat model that isn’t a
            reasoning model. Now: {effective}.
          </span>
        </div>
      </div>
      <RoleGate orgId={orgId}>
        <Select
          aria-label='Utility model'
          className='w-full md:w-[280px]'
          value={view?.configuredModelConfigId ?? ''}
          loading={save.isPending}
          onChange={(v: string) =>
            save.mutate(v || null, {
              onSuccess: () => toast.success('Utility model saved'),
              onError: () => toast.error("Couldn't save the utility model. Try again.")
            })
          }
          options={[
            { value: '', label: 'Automatic (cheapest non-reasoning)' },
            ...chatModels.map((mc) => ({ value: mc.id, label: mc.modelName }))
          ]}
          suffixIcon={<Icons.chevronsUpDown size={18} className='text-ink-4' />}
        />
      </RoleGate>
    </div>
  );
}
