# Gitless projects: the virtual repository

A project without a git host is **gitless**. It versions its definitions exactly like a git-backed
project — same files, same document model, same fork/merge semantics — except that the "repository"
is the platform's own: one set of files per environment in Postgres.

## One code path

| | Git-backed project | Gitless project |
|---|---|---|
| Where the files live | the branch on GitHub / Gitea / GitLab | `environment_documents(environment_id, path, content, blob_sha)` |
| Port | `GitHubProviderAdapter`, `GiteaProviderAdapter`, `GitLabProviderAdapter` | `GitlessRepositoryAdapter` (`GitProvider.GITLESS`) |
| Repository / branch | owner/name, branch name | `gitless/<projectId>`, the environment's branch name (a virtual name: optional on create, derived from the environment name's slug, `-2`, `-3`, … when taken) |
| A UI edit | `GitWriteService`: compare-and-swap on the file's blob sha, commit (open env) or PR (protected env) | the same `GitWriteService` call (open env); never a PR: a protected env refuses it (409 `ENVIRONMENT_PROTECTED`) |
| Version token (`baseCommitSha`, `STALE_BASE`) | the file's git blob sha | the file's git blob sha (same function) |
| Postgres index | synced from the branch (`ConfigEntityUpsertService`) | synced from the documents (same service) |
| V4 `versionID` | blob shas of every definition | the same |
| Fork | new branch + resync | files copied + merge bases recorded + index synced |
| Merge | the host's merge / pull request | field-level 3-way merge of canonical documents |
| Merge preview detail | field-level entries per changed definition (target vs. source documents, `BranchPreviewDiff`) | field-level entries from the 3-way merge |

`GitRefs` resolves where an environment's files live for any project; every write path
(`DefinitionWriteService`, `SkillService`, `DeclarationChangeService`) and the resync go through
it, so there is no separate gitless write branch any more.

## Documents

The file layout is the git one (`agents/<slug>/agent.yaml`, `tools/<slug>/tool.yaml`,
`knowledge/<slug>/kb.yaml`, `functions/<slug>/function.yaml`, `skills/<slug>/SKILL.md` +
`references/*.md`, `state/variables.yaml`, `variables.yaml`, `project.yaml`), written by the same
serializer (`YamlEntitySerializer`). Each environment's files have a head (a digest of every
`path:blob`), used as the commit sha of rows synced from them.

For diff and merge, a definition is its **canonical document** (`DefinitionDocuments`): the
`DefinitionKind#toCanonicalMap` of its parsed files as a JSON tree — the same model git files are
parsed into. Two normalizations make documents comparable across environments: the stable `id` is
identity metadata, not content (re-attached when rendering: the target's id when it has the
definition), and a knowledge base's `sources` list becomes an object keyed `<type>:<uri|name>` so
each source merges as an entry.

## Fork and merge

- **Fork** (`GitlessRepositoryService.fork`): every file is copied into the new environment, each
  definition's canonical document becomes the pair's merge base (`environment_merge_bases(child,
  parent, path, content)`), and the copy is indexed. Variable values, state declarations and
  webhooks are copied separately (secret values never).
- **Diff** (`GitlessDiffService`): per primary path, base vs. source vs. target documents. Source
  unchanged → nothing; only the source changed → `MODIFIED`; both changed → field-level 3-way merge
  (`GitlessFieldMerge`; `tools`, `knowledge_bases`, `subagents`, `sources`, `references` and
  `variables` merge per entry) → `MODIFIED` or `CONFLICT` on the same field/entry; deleted on one side
  and changed on the other → `CONFLICT`; no base → `ADDED`, or an add/add `CONFLICT` when both sides
  created different documents.
- **Merge** (`GitlessMergeService`): all or nothing. Merged documents are rendered back to files in
  the target, a deletion removes every file of the definition, and the target's index is synced
  from the changed files. Relation changes are written as `MERGE_APPLY` audit rows; a relation entry
  naming a definition the target lacks stays in the file (as in git) and is reported `unapplied`.
  The environment's main agent cannot be deleted by a merge.
- **Preview counts** (`GitlessDiffService.Divergence`): the same meaning as git's, counted in
  definitions instead of commits. `aheadBy` = definitions the source changed (added, modified or
  deleted) since the merge base, `behindBy` = definitions the target changed since it, `diverged` =
  both non-zero. A definition both sides changed counts on both sides, even when the field-level
  merge is clean or the two edits are identical. Without a base, a definition only one side has
  counts for that side, and one both sides created differently counts for both. `autoMergeable` is
  exact: no unresolved conflict. `diverged` does not mean "conflicts": a diverged preview can merge
  cleanly. `changedFiles`/`entries` are what the merge would do, so a change the target already
  holds is in `aheadBy` but not in `entries`. The virtual repository's `compareRefs(base, head)`
  returns the same counts (head = source, base = target).
- **Merge base advance**: after a merge, every definition the source has gets the source's document
  as its new base; definitions the source no longer has lose theirs.
- **Conflicts** are persisted (`sync_conflicts`, `GITLESS_MERGE_CONFLICT`) with field-level detail and
  resolved with keep-source, keep-target or a choice per field; the merge preview applies stored
  resolutions. Field paths are canonical document keys (`instructions`, `tools/<slug>`, …).

## Protected environments

An ADMIN marks an environment protected with `PATCH /api/v1/environments/{envId}`
`{"isProtected": true|false}` (MEMBER → 403; audited as `environment.protection.changed`; returns the
`EnvironmentSummary`). In a git-backed project a protected environment turns every UI edit into a
pull/merge request. The virtual repository has no pull requests, so in a gitless project a
protected environment **refuses UI definition writes** — agents, tools, knowledge bases (and their
sources), functions, skills, relations and the declaration files (`variables.yaml`,
`state/variables.yaml`, `project.yaml`) — with 409
`{"errorCode": "ENVIRONMENT_PROTECTED", "message": "... changes arrive only by merging another environment into it."}`.
Changes reach it only by merging another environment into it: make the edit in a fork, then merge.

The gate is `GitRefs.protectedWrites`, which every UI write path asks before writing; the merge
(`GitlessMergeService`), fork and resync write documents through `GitlessRepositoryService` and never
pass through it. A value-only variable edit (values are never in `variables.yaml`) is not a
definition write and stays allowed, as does anything Postgres-only (secrets, webhooks).

## Migration (V13_2)

`V13_2__gitless_virtual_repository.sql` creates the two tables. `GitlessRepositoryBackfill` (an
`ApplicationRunner`, idempotent, `platform.gitless.backfill-on-startup`) then:

1. renders the files of every gitless environment that has none from its current rows — exactly
   what a UI save writes — and re-indexes it, so each row is anchored to its file's blob sha;
2. converts every `environment_fork_snapshots` row (the former per-entity merge base, a camelCase
   content map) into an `environment_merge_bases` document and deletes it. The base document is the
   side whose current content still equals the old snapshot (checked with the frozen former content
   model, `gitless/legacy`); when both sides changed since, the parent's document is used.

`environment_fork_snapshots` is no longer written, and the backfill skips the conversion when the
table is gone. It is deliberately **not** dropped yet: dropping it in a migration would run before the
startup backfill of a deployment upgrading straight from an older version and lose its merge bases.
Drop it in a later release, once every deployment has started at least once on V13_2+.

## Known limits

- A gitless environment has no pull requests (see "Protected environments").
