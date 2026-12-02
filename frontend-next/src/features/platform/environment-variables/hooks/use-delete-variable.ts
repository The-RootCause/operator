'use client';

import * as React from 'react';
import { toast } from 'sonner';
import { useDeleteEnvironmentVariable } from '../api/mutations';
import { announceChange } from '../lib/announce-change';
import type { EnvVar } from '../lib/variable-schema';

/**
 * Delete-with-confirmation state for the matrix: `request` opens the confirm modal, `confirm`
 * deletes (or, in a protected environment, proposes the removal as a pull request).
 */
export function useDeleteVariable(envId: string, onDeleted?: (variable: EnvVar) => void) {
  const deleteVariable = useDeleteEnvironmentVariable(envId);
  const [target, setTarget] = React.useState<EnvVar | null>(null);

  function confirm() {
    if (!target) return;
    deleteVariable.mutate(target.id, {
      onSuccess: (result) => {
        announceChange(result, `Deleted "${target.key}"`);
        if (!result.proposed) onDeleted?.(target);
        setTarget(null);
      },
      onError: () => toast.error("Couldn't delete variable. Try again.")
    });
  }

  return {
    target,
    request: setTarget,
    cancel: () => setTarget(null),
    confirm,
    isPending: deleteVariable.isPending
  };
}
