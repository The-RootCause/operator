'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { updateOrganization } from './service';
import { orgKeys } from './queries';

export function useUpdateOrganizationDomain(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (domain: string | null) => updateOrganization(orgId, domain),
    onSuccess: (organization) => {
      queryClient.setQueryData(orgKeys.detail(orgId), organization);
      void queryClient.invalidateQueries({ queryKey: orgKeys.list() });
    }
  });
}
