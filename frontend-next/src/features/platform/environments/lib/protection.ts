/**
 * What a protected environment means for edits (`EnvironmentSummary.isProtected`, set by an ADMIN
 * via `PATCH /api/v1/environments/{envId}` `{isProtected}`; docs/gitless.md "Protected environments"):
 * - git-backed project: a UI edit becomes a pull/merge request instead of a direct commit;
 * - gitless project (no pull requests): UI edits are refused (409 `ENVIRONMENT_PROTECTED`); the
 *   environment only changes by merging another environment into it.
 */

/** One line for the overview header: how an edit made here lands. */
export function editModeLine(isProtected: boolean, isGitless: boolean): string {
  if (!isProtected) return 'Edits here are saved directly.';
  return isGitless
    ? 'This environment is protected: changes arrive only by merging another environment into it.'
    : 'This environment is protected: edits here open a merge request.';
}

/** The protection setting's explanation, for the current project's versioning mode. */
export function protectionDescription(isGitless: boolean): string {
  return isGitless
    ? "Protected environments can't be edited directly: changes arrive only by merging another environment into it. Make the change in a fork, then merge."
    : 'Edits become pull requests (merge requests) instead of direct commits.';
}
