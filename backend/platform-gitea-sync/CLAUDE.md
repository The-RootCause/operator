# CLAUDE.md — platform-gitea-sync

`GitProviderPort` (`platform-syncintegration`) implementation for Gitea, a lightweight self-hosted
git host. Exists purely as a local/self-hosted test target — see `infra/docker-compose.yml`'s
seeded `gitea`/`gitea-init` services — so the full UI-edit → git write path (branch, commit, PR) is
exercisable end to end with zero real GitHub/GitLab account or network access. It's a fully real
adapter against Gitea's real REST API, not a mock; nothing stops pointing a real project at a
self-hosted Gitea instance in production too.

## Dependency rules

Depends only on `platform-domain` + `platform-syncintegration` (never `platform-persistence`
directly) — mirrors `platform-github-sync`'s and `platform-gitlab-sync`'s module boundary, kept
buildable/testable standalone. Uses a plain Spring `RestClient` (`spring-web` +
`jackson-databind`), no Gitea SDK library.

## `GiteaProviderAdapter`

Package `com.platform.giteasync`, single class `GiteaProviderAdapter implements GitProviderPort`.

```java
public GiteaProviderAdapter(String baseUrl, String username, String password)
```

Builds its own internal `RestClient` with an `Authorization: Basic base64(username:password)`
default header baked in. A package-visible `GiteaProviderAdapter(String baseUrl, RestClient
restClient)` constructor exists for tests that want to inject a pre-built client.

**Auth is HTTP Basic, deliberately not a token.** Gitea's token-issuing API mints a random token
value the docker-compose seed script (`infra/gitea/seed.sh`) can't pin to a known constant, which
would make seeding non-deterministic. A fixed username+password the seed script itself chooses
(`gitea admin user create --username ... --password ...`) keeps seeding fully reproducible, and
Gitea's REST API fully supports Basic Auth on every endpoint this adapter calls.

**Config** (bound in `platform-application`'s `config/GiteaProperties`, wired by
`gitprovider/GitProviderAdapterBeansConfig`, not in this module):
- `gitea.base-url` / env `GITEA_BASE_URL` — e.g. `http://gitea:3000` (container-to-container) or
  `http://localhost:23001` (host-run backend, see `infra/docker-compose.yml`'s published port).
- `gitea.username` / env `GITEA_ADMIN_USERNAME` — matches `infra/.env`'s seeded bot username
  (`platform-bot` by default).
- `gitea.password` / env `GITEA_ADMIN_PASSWORD` — matches `infra/.env`'s seeded bot password.

## API-shape gotchas (verified against Gitea's real published Swagger spec, `gitea.com/swagger.v1.json`)

- **`getFileContent`'s query parameter is `ref`, not `branch`** (`GET
  /repos/{owner}/{repo}/contents/{filepath}?ref={branch}`) — the response's `content` field is
  base64 (sometimes whitespace-wrapped; the adapter strips all whitespace before decoding) and
  `sha` is the git blob sha, used verbatim as `GitFileContent.contentSha()`.
- **Create vs. update is one endpoint pair, distinguished by HTTP method and the presence of
  `sha`**: `POST .../contents/{filepath}` (`CreateFileOptions`, no `sha` field at all) to create;
  `PUT .../contents/{filepath}` (`UpdateFileOptions`, `sha` required) to update. Passing `sha` to
  the `POST` endpoint isn't even a valid field on that request DTO — the adapter picks the method
  based on whether `baseContentSha` is null, never sends both.
- **Request body `content` must be base64-encoded** (`UpdateFileOptions`/`CreateFileOptions`'s
  `content` field — confirmed `x-go-name: ContentBase64` in the swagger def) — same as GitHub,
  unlike GitLab's plain-text Repository Files API.
- **The response's commit-sha field is `commit.sha`** (`FileResponse.commit` is a
  `FileCommitResponse`, whose sha field is literally named `sha`), and the new blob sha is
  `content.sha` (`FileResponse.content` is a `ContentsResponse`). Both map directly into
  `GitCommitResult`.
- **Branch creation's response `commit` field is a *different* shape than the Contents API's** —
  `POST /repos/{owner}/{repo}/branches` returns a `Branch`, whose `commit` field is a
  `PayloadCommit`, and *that* type's commit-sha field is named `id`, not `sha`. Easy to get wrong
  by pattern-matching the Contents API's `commit.sha` — verified by inspecting the swagger
  definitions directly, not by assumption.
- **Branch-creation request body**: `new_branch_name` (required) + `old_ref_name` (the base to
  branch from). Gitea's swagger also lists an `old_branch_name` field but marks it
  `x-deprecated: true` in favor of `old_ref_name` — this adapter uses the non-deprecated field.
- **Pull request fields**: `POST /repos/{owner}/{repo}/pulls` takes `head`/`base`/`title`/`body`;
  the response's PR number field is `number` (an integer — converted to `String` for
  `GitChangeRequestRef.id()`, matching the port's GitHub-parity contract) and the URL field is
  `html_url`.
- **No separate tree/blob/commit dance for the scratch-branch step** — unlike
  `GitHubProviderAdapter` (which uses GitHub's Git Data API for `commitFileToBranch`), Gitea's
  Contents API is already atomic-branch-aware: the `branch` field in the create/update-file request
  body is simply whichever branch the caller wants the commit to land on. So `commitFileToBranch`
  and `writeFileDirect` share the exact same private helper, differing only in which branch name is
  passed.
- **Gitea's health endpoint is real and documented**: `GET /api/healthz` (outside `/api/v1`, at the
  server root) returns `{"status":"pass",...}` once the DB/cache are up — confirmed live against a
  running container, not assumed from docs alone.
- **File-path URL encoding**: a file path can contain `/` as a real directory separator. Encoding
  the whole path as a single URI template variable turns `/` into `%2F`, which Gitea's router
  doesn't decode back before matching — the adapter splits on `/` and percent-encodes each segment
  individually, then rejoins with literal `/`.

## Live verification

Brought up `gitea`/`gitea-init` via `docker compose -p platform-gitea-verify up -d gitea
gitea-init`, confirmed `/api/healthz` responds, confirmed the seeded `platform-bot/test-repo`
repo and its `README.md`/`agents/.gitkeep`/`tools/.gitkeep` files are real via `curl`, then ran
`GiteaProviderAdapterLiveIT` (`src/test/java/.../GiteaProviderAdapterLiveIT.java`, gated on
`GITEA_LIVE_TEST=true` so it never runs as part of a normal `./gradlew test`) against that live
instance — all 5 cases passed, including a full `createBranch` → `commitFileToBranch` →
`openChangeRequest` flow, independently re-verified afterward via direct `curl` against Gitea's own
branches/pulls endpoints (a real `sync/live-it-*` branch and a real PR #1 existed). Re-running
`gitea-init` a second time against the same volume was also verified idempotent (every step logs
"already exists, skipping" and exits 0). Teardown: `docker compose -p platform-gitea-verify down
-v` — confirmed no containers/volumes/network left behind.
