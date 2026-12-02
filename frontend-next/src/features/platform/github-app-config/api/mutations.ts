'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { saveGithubAppConfig, type SaveGithubAppConfigInput } from './service';
import { githubAppConfigKeys } from './queries';

export function useSaveGithubAppConfig(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: SaveGithubAppConfigInput) => saveGithubAppConfig(orgId, input),
    onSuccess: (summary) => {
      queryClient.setQueryData(githubAppConfigKeys.detail(orgId), summary);
    }
  });
}
