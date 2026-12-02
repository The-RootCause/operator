"use client";

import { useMutation, useQueryClient } from "@tanstack/react-query";
import { saveSsoConfig, type SaveSsoConfigInput } from "./service";
import { ssoConfigKeys } from "./queries";

export function useSaveSsoConfig(orgId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: SaveSsoConfigInput) => saveSsoConfig(orgId, input),
    onSuccess: (summary) => {
      queryClient.setQueryData(ssoConfigKeys.detail(orgId), summary);
    },
  });
}
