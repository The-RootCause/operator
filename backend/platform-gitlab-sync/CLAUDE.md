# CLAUDE.md — platform-gitlab-sync

`GitProviderPort` (from `platform-syncintegration`) implementation for GitLab — the second git
host behind the provider-agnostic UI-edit → git write path, alongside `platform-github-sync`
(GitHub) and `platform-gitea-sync` (self-hosted Gitea, local test target). See
[backend/CLAUDE.md](../CLAUDE.md)'s module graph and `platform-syncintegration/CLAUDE.md`.

## What's here

`GitLabProviderAdapter` (`com.platform.gitlabsync`) — a plain, framework-free class (no
`@Component`/`@Service`, matching `GitHubProviderAdapter`'s convention) implementing all five
`GitProviderPort` methods against GitLab's real REST API v4, via a hand-rolled Spring `RestClient`
— deliberately no GitLab SDK dependency. Bean wiring (constructing it with real config and
registering it so `GitProviderRegistry` picks it up) happens in `platform-application`, not here.

## Dependency rules

Depends only on `platform-domain` + `platform-syncintegration` (never `platform-persistence`
directly) — same boundary as `platform-github-sync`, for the same reason: buildable/testable
standalone.

## Config (bound in `platform-application`: `config/GitLabProperties`, wired by `gitprovider/GitProviderAdapterBeansConfig`)

- `gitlab.base-url` / env `GITLAB_BASE_URL` — GitLab instance base URL, e.g.
  `https://gitlab.com` or a self-hosted instance's origin. No trailing slash required (the
  adapter strips one if present).
- `gitlab.token` / env `GITLAB_TOKEN` — a personal or project access token with API scope, sent
  as the `PRIVATE-TOKEN` header on every request.

`GitLabProviderAdapter(String baseUrl, String token)` is the production constructor (builds its
own `RestClient` from `RestClient.builder()`); a package-private
`GitLabProviderAdapter(String baseUrl, String token, RestClient.Builder builder)` overload exists
purely so tests can bind a `MockRestServiceServer` to the same builder before it's built.

## Documented API-limitation tradeoffs

- **No blob-sha compare-and-swap on file update.** GitHub's Contents API takes a `sha` param as a
  true server-side CAS precondition; GitLab's Repository Files API has no equivalent. The closest
  thing is `last_commit_id`, which this adapter fetches via a fresh `GET` immediately before every
  `PUT` and passes through — a best-effort, provider-side belt-and-suspenders check *on top of*
  (never instead of) `GitWriteService`'s own `getFileContent`-then-compare immediately before
  calling into this port.
- **`iid` vs `id` for merge requests.** GitLab's merge request response carries two numbers: a
  global `id` and a project-scoped `iid`. `GitChangeRequestRef.id()` is built from `iid` —
  `String.valueOf(iid)` — because that's GitLab's actual equivalent of GitHub's small, human-facing
  PR number (`GitWriteService.PullRequestResult.prNumber` is parsed straight back into an `int`).
  Using the global `id` here would be wrong and would produce enormous, non-human-facing numbers.
- **Two extra GET calls after every direct write.** Neither the create/update Repository Files
  response (`{"file_path":..., "branch":...}` only) nor the multi-action Commits API response
  (`{"id": "<commit sha>"}` only, no blob id) hands back everything `GitCommitResult` needs.
  `writeFileDirect` recovers both values with two follow-up GETs: `GET .../repository/branches/
  <branch>` for the new commit sha (the branch tip), then `GET .../repository/files/<path>` again
  for the new `blob_id`. This is a real GitLab API shape, not a shortcut — documented again inline
  at the call site. `commitFileToBranch` deliberately does *not* pay this cost: it returns
  `contentSha=null`, matching `GitHubProviderAdapter.commitFileToBranch`'s same documented
  rationale — `GitWriteService`'s pull/merge-request path never reads that field, only
  `GitChangeRequestRef` built afterward matters there.

## Testing

`GitLabProviderAdapterTest` uses Spring Test's `MockRestServiceServer` bound to the adapter's own
`RestClient.Builder` (via the package-private three-arg constructor) to assert the exact HTTP
method/path/headers/body sent for every port method, including the 404→`Optional.empty()` case
and the create-vs-update branching on `baseContentSha == null`. No real network call; no live
GitLab account needed to run `./gradlew :platform-gitlab-sync:test`.

**Not verified against a real GitLab instance** — the adapter is unit-tested only. A live check
needs either a real gitlab.com account + personal access token or a self-hosted GitLab server
(heavyweight — unlike Gitea, there's no lightweight GitLab container suited to
`infra/docker-compose.yml`'s local-test pattern; see below). The endpoints, request/response shapes, and
`iid`/`last_commit_id` semantics referenced above are taken directly from GitLab's own published
REST API v4 documentation (https://docs.gitlab.com/ee/api/), not guessed.

## Why there is no bundled GitLab container

Unlike Gitea, GitLab CE is not bundled in `infra/docker-compose.yml` for local live testing. Its
resource footprint is too large for a typical developer Docker VM:

- `gitlab/gitlab-ce` is a ~5GB image with no arm64 build, so on Apple Silicon it runs under amd64
  emulation, adding CPU/memory overhead.
- Even run standalone inside a 4GB container memory cap, with `gitlab.rb` trimmed hard
  (`puma['worker_processes'] = 0`, `sidekiq['max_concurrency'] = 5`, and
  `prometheus_monitoring`/`grafana`/`alertmanager`/`node_exporter`/`redis_exporter`/
  `postgres_exporter`/`gitlab_exporter`/`gitlab_kas` all disabled — a configuration GitLab itself
  documents as unsupported), it hits cgroup OOM kills during the initial `gitlab-ctl reconfigure`
  (Puma/Sidekiq/Gitaly/Workhorse/PostgreSQL/Redis all starting together) and then sits at 100% of
  the cap with sustained CPU after reporting healthy. That leaves nothing for the rest of the stack
  on a default ~8GB Docker Desktop VM.

Live verification therefore needs either a Docker VM with substantially more memory or a real
gitlab.com account + personal access token. The adapter remains implemented and unit-tested
against `MockRestServiceServer`, not live-verified; this is a resourcing constraint, not a code
defect.
