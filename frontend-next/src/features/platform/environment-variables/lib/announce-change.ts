import { toast } from 'sonner';

/**
 * Toast for a declaration write (variables, state variables): a protected environment answers
 * `202` and only proposes the change as a pull request — nothing changes until it merges — so the
 * toast says so and links the PR. Same toast-with-"Open"-action pattern the skills and functions
 * editors use for their change proposals.
 */
export function announceChange(
  result: { proposed?: boolean; pendingPrUrl?: string | null } | undefined,
  done: string
) {
  if (result?.proposed || result?.pendingPrUrl) {
    const url = result.pendingPrUrl;
    toast.success('Proposed as a pull request', {
      description: 'Nothing changes here until it is merged.',
      action: url
        ? { label: 'Open', onClick: () => window.open(url, '_blank', 'noopener') }
        : undefined
    });
  } else {
    toast.success(done);
  }
}
