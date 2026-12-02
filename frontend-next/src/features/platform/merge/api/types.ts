import type { ConflictSummary, MergePreviewResult } from '@/types/platform';

// Hand-authored merge-outcome types keyed on the REAL backend contract — deliberately NOT the
// `MergeSuccessResult`/`MergePullRequestResult`/`MergeExecutionResult`/`MergeConflictErrorShape`
// types already in `@/types/platform`, which key on `outcome`/`errorCode` fields. Those still
// encode a guess made before `MergeController` existed; per
// `backend/platform-api/.../controller/MergeController.java`, the real controller returns
// `{status: 'MERGED'|'CONFLICT'|'PULL_REQUEST', ...}` — a `status` discriminator, no `errorCode`
// field on the 409 body at all. Building against that stale guess would silently break
// conflict/outcome detection. Do not import the `@/types/platform` merge types for
// this endpoint's response — use these instead.

export type MergeOutcome =
  | { status: 'MERGED'; mergeCommitSha: string }
  | { status: 'PULL_REQUEST'; prNumber: number; prUrl: string }
  | { status: 'CONFLICT'; conflictingFiles: string[] };

// `GET /api/v1/conflicts/{conflictId}/detail` — hand-authored, not (yet) in the checked-in OpenAPI
// snapshot (same `as any`-cast-`platformApi.GET` treatment `github-app-config/api/service.ts` and
// `knowledge-bases/api/service.ts` give their own not-yet-generated endpoints). Ported field-for-
// field from the real Java shape, `SyncConflictService.ConflictDetail`/`ConflictSide`
// (`backend/platform-application/.../sync/SyncConflictService.java`).
//
// Every `ConflictSide` field past `sha` is genuinely nullable and MUST be rendered as an empty
// state ("—"), never treated as an error: a `null` `sha` means this side has no real git object at
// all (e.g. a `STALE_BASE` conflict's abandoned "ours" edit, which was never committed); a non-null
// `sha` with `null` `content`/commit fields means the object exists but the backend couldn't
// cheaply resolve it (blob content fetch failed, or the commit-history search came up empty within
// its bounded lookback — see that Java class's javadoc). This is a real, expected outcome for a
// live system, not a bug to work around.
export interface ConflictSide {
  sha: string | null;
  content: string | null;
  commitMessage: string | null;
  authorName: string | null;
  committedAt: string | null;
}

export interface ConflictDetail {
  id: string;
  entityType: string;
  entityId: string;
  kind: string;
  base: ConflictSide;
  ours: ConflictSide;
  theirs: ConflictSide;
}

// ---- Gitless merge detail — hand-authored from the Java records ----
//
// `MergePreviewResult.entries` (`backend/.../merge/MergePreviewEntry.java`): per-entity detail of
// what a gitless merge will actually do — field-level `changes` from the target as it is now to
// the content the merge writes (the field-merged result, not the source's definition), relation
// entries included (`toolGrants/<tool slug>`, `knowledgeBases/<kb slug>`, `subagents/<agent slug>`,
// `sources/<TYPE:ref>`), and `conflicts` for a CONFLICT. `null` on the git-backed path.

export interface MergeFieldChange {
  path: string;
  field: string;
  key: string | null;
  before: unknown;
  after: unknown;
  /** What happens to the field / relation entry — `before`/`after` are null when absent. */
  change?: 'ADDED' | 'REMOVED' | 'CHANGED';
}

export interface MergeFieldConflict {
  path: string;
  field: string;
  key: string | null;
  base: unknown;
  source: unknown;
  target: unknown;
}

export interface MergePreviewEntry {
  /** `agent` | `tool` | `knowledge_base` — the same prefix `changedFiles` labels use. */
  entityType: string;
  slug: string;
  action: 'ADDED' | 'MODIFIED' | 'DELETED' | 'CONFLICT';
  /** A stored conflict resolution produced this change. */
  resolved: boolean;
  changes: MergeFieldChange[];
  conflicts: MergeFieldConflict[];
}

export type GitlessMergePreview = MergePreviewResult & { entries?: MergePreviewEntry[] | null };

/** `GET /environments/{envId}/merge-targets` (`EnvironmentMergeQueryService.MergeTarget`). */
export interface MergeTarget {
  environmentId: string;
  /** `PARENT` (forked from it — the default), `CHILD` (forked from this one), `BRANCH` (git-backed: any env). */
  relation: 'PARENT' | 'CHILD' | 'BRANCH';
}

export type GitlessFieldChoice = 'SOURCE' | 'TARGET' | 'CUSTOM';

/** `sync_conflicts.details` of a `GITLESS_MERGE_CONFLICT` row (`GitlessConflictService.detailsFor`). */
export interface GitlessConflictDetails {
  sourceEnvironmentId: string;
  targetEnvironmentId: string;
  entityType: string;
  slug: string;
  conflictKind: 'FIELDS' | 'ADD_ADD' | 'SOURCE_DELETED' | 'TARGET_DELETED';
  /** False when the source deleted the target's main agent — only the target's version can be kept. */
  keepSourceAllowed: boolean;
  fields: (MergeFieldConflict & { customAllowed: boolean })[];
  baseContent: unknown;
  sourceContent: unknown;
  targetContent: unknown;
  resolution: {
    strategy: 'keep-source' | 'keep-target' | 'fields';
    fields: Record<string, { choice: GitlessFieldChoice; value?: unknown }>;
  } | null;
}

/**
 * `GET /environments/{envId}/conflicts` row as the backend returns it now: the generated
 * `ConflictSummary` plus `targetEnvironmentId`/`gitless` (both null for git sync conflicts) and the
 * `GITLESS_MERGE_CONFLICT` kind. Gitless rows are listed while OPEN and while RESOLVED (waiting for
 * the next merge to apply them).
 */
export type MergeConflictSummary = Omit<ConflictSummary, 'kind'> & {
  kind: ConflictSummary['kind'] | 'GITLESS_MERGE_CONFLICT';
  targetEnvironmentId: string | null;
  gitless: GitlessConflictDetails | null;
  /** The merge source whose merge produced the conflict (the env the row is stored on). */
  sourceEnvironmentId?: string | null;
  /**
   * Relative to the environment the list was fetched for: `OUTGOING` = its own merge into
   * `targetEnvironmentId`; `INCOMING` = `sourceEnvironmentId` merging into it. Null for git rows.
   */
  direction?: 'OUTGOING' | 'INCOMING' | null;
};

export interface GitlessFieldChoiceInput {
  path: string;
  choice: GitlessFieldChoice;
  value?: unknown;
}
