'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { conversationKeys } from './queries';
import { resetActiveAgent } from './service';

/** Reset the active agent to the root; refreshes the chip and the timeline (a reset is a timeline event). */
export function useResetActiveAgent(conversationId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: () => resetActiveAgent(conversationId),
    onSuccess: (view) => {
      queryClient.setQueryData(conversationKeys.activeAgent(conversationId), view);
      void queryClient.invalidateQueries({ queryKey: conversationKeys.timeline(conversationId) });
    }
  });
}
