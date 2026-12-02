# CLAUDE.md — platform-github-sync

The GitHub adapter: GitHub App auth, the `GitProviderPort` implementation for GitHub, repo
provisioning, the GitHub webhook endpoint (`/webhooks/github`) and the GitHub-only atomic
environment merge. Everything provider-neutral (definition parsing, YAML serialization, the semantic
diff, `GitWriteService`, `BranchSyncCoordinator` and the Gitea/GitLab webhook controller) lives in
`platform-syncintegration` — see its `CLAUDE.md`. See [backend/CLAUDE.md](../CLAUDE.md)'s module
graph and its last gotcha (GitHub App credentials are real but the seeded dev project's
`github_repo_owner`/`github_repo_name` are empty — any GitHub git-write path 500s with
`GitHubSyncException: No GitHub App installation registered for null/null` until that's fixed,
which is expected, not a bug in this module).

## Dependency rules

Depends only on `platform-domain` + `platform-syncintegration` — **never** `platform-persistence`
directly (per this module's own `build.gradle.kts` comment: kept buildable/testable standalone,
with no database). It defines the `GitHubInstallationResolver` port that `platform-application`
implements against real repositories (the provider-neutral webhook ports `EnvironmentLookup` /
`DeliveryDeduplicationPort` / `GitWebhookSecretResolver` are in `platform-syncintegration`'s
`com.platform.sync.webhook`) — if you need a persistence-backed lookup from in here, add/extend a
port instead of reaching for persistence types directly.

## Package layout

- **`app/`** — GitHub App auth: `GitHubAppAuthenticator`, `GitHubAppCredentials` +
  `GitHubAppCredentialsProvider` (with `EnvGitHubAppCredentialsProvider` as the real impl),
  `GitHubClientFactory`, `InstallationTokenProvider`, and the `GitHubInstallationResolver` port
  (implemented by `platform-application`'s `gitprovider/github/GitHubInstallationResolverImpl`).
- **`client/`** — `GitHubDataApiClient`, the thin wrapper over `org.kohsuke:github-api` calls this
  module's services actually make.
- **`merge/`** — `EnvironmentMergeService` (the no-PR atomic merge is GitHub-only; it calls
  `GitHubDataApiClient` directly for that path). `SemanticDiffService` moved to
  `platform-syncintegration` (`com.platform.sync.diff`); the `ConflictNotificationPort` that writes
  `sync_conflicts` rows is `platform-application`'s `ConflictNotificationServiceImpl`.
- **`provisioning/`** — `ProjectRepositoryProvisioner` (creates a new project's repo via GitHub's
  "generate from template" API — `POST /repos/{template_owner}/{template_repo}/generate`, wrapped
  by `github-api` as `GHCreateRepositoryBuilder#fromTemplateRepository`; returns only git-side
  facts, persisting the `environments` row is `platform-application`'s job).
- **`webhook/`** — `GitHubWebhookController` (`/webhooks/github`), `WebhookSignatureVerifier`
  (HMAC-SHA256 over `X-Hub-Signature-256`, constant-time via `MessageDigest.isEqual` — never
  `String.equals`, never logs the secret), `PushEventHandler` (maps GitHub's push payload onto the
  neutral `com.platform.sync.webhook.PushEvent` and hands it to `BranchSyncCoordinator`), and the
  `PullRequestEvent`/`PullRequestReviewEvent` records + their `*Handler`s.
- **`write/`** — `GitHubProviderAdapter` (the `GitProviderPort` implementation for GitHub, a pure
  wrapper over `GitHubDataApiClient`). The provider-agnostic `GitWriteService`, `CorrelationTrailer`
  and `YamlEntitySerializer` are in `platform-syncintegration` (`com.platform.sync.write` /
  `com.platform.sync.serialize`). See `backend/CLAUDE.md`'s "GitProviderPort" section for the full
  multi-provider design (`platform-gitlab-sync`/`platform-gitea-sync` are the other two adapters, in
  their own modules).

## Conventions

- New GitHub webhook event types get a record (`PullRequestEvent`-style) + a dedicated
  `*EventHandler`, wired through `GitHubWebhookController` — don't grow a single handler to cover
  multiple event shapes. Anything every provider needs belongs in `platform-syncintegration`.
- Anything this module needs from Postgres goes through a new `platform-syncintegration` port, not
  a direct dependency edge — that's the whole reason `platform-syncintegration` exists as a
  separate module (see its own CLAUDE.md).
