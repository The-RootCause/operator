'use client';

// Real backend calls via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client`. Per-org GitHub App config (this used to be a single
// instance-wide `.env`-configured GitHub App only). Backend: `GET/PUT /api/v1/orgs/{orgId}/github-app-config`, built concurrently
// with this frontend pass — see `backend/CLAUDE.md`/the controller itself for the final landed
// shape; not yet in the checked-in OpenAPI snapshot, so `platformApi.GET`/`PUT` are cast through
// `as any` here, same treatment `knowledge-bases/api/service.ts` and `tools/api/service.ts` give
// endpoints their own snapshot predates. Swap for real generated calls once `bun run api:codegen`
// is re-run against a live backend carrying this route.
//
// `GithubAppConfigSummary` never carries real secret/key material — `GET` only reports whether a
// private key / webhook secret is set (`hasPrivateKey`/`hasWebhookSecret`), never the values
// themselves. `appId` is NOT secret (it's a public identifier on the GitHub App's own settings
// page), so it's fine to display and to pre-fill back into a "reconfigure" form.
//
// Contract (`GitHubAppConfigController`/`GitHubAppConfigSummary`): (1) `GET` is always 200 — an
// org with no App of its own gets `configured: false` with `id`/`appId`/timestamps null (it
// used to be a bare 404, which logged a console error on every settings and org-overview load).
// (2) `webhookSecret` is REQUIRED on first-time create, same as `privateKeyPem` — the service throws
// `IllegalArgumentException` ("webhookSecret is required when configuring a GitHub App for the
// first time") if it's blank and no row exists yet; only on a reconfigure (a row already exists)
// does a blank/omitted `webhookSecret` mean "leave unchanged". The real summary also carries
// `id`/`organizationId`, unused by this frontend today but included for shape fidelity.

import { platformApi } from '@/lib/platform-api/typed-client';

export interface GithubAppConfigSummary {
  /** `null` when `configured` is false. */
  id: string | null;
  organizationId: string;
  /** `null` when this org has no GitHub App of its own configured (falls back to the platform-wide App). */
  appId: string | null;
  hasPrivateKey: boolean;
  hasWebhookSecret: boolean;
  createdAt: string | null;
  updatedAt: string | null;
  /** False when the org has no GitHub App of its own (repos sync through the platform-wide App, if any). */
  configured: boolean;
  /** Whether the instance has a platform-wide GitHub App (env vars + key file). Optional. */
  platformDefaultConfigured: boolean;
}

export async function getGithubAppConfig(orgId: string): Promise<GithubAppConfigSummary> {
  const get = platformApi.GET as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet
  const { data, error } = await get('/api/v1/orgs/{orgId}/github-app-config', {
    params: { path: { orgId } }
  });
  if (error) throw error;
  return data as unknown as GithubAppConfigSummary;
}

export interface SaveGithubAppConfigInput {
  appId: string;
  /** Omitted/undefined means "leave the currently-stored private key unchanged" on a reconfigure — required on first-time create. Never re-sent from a value read back from `GET`. */
  privateKeyPem?: string;
  /** Omitted/undefined means "leave the currently-stored webhook secret unchanged" on a reconfigure — ALSO required on first-time create (real backend validation, not just `privateKeyPem`). */
  webhookSecret?: string;
}

export async function saveGithubAppConfig(
  orgId: string,
  input: SaveGithubAppConfigInput
): Promise<GithubAppConfigSummary> {
  const put = platformApi.PUT as any; // eslint-disable-line @typescript-eslint/no-explicit-any -- see header comment
  const { data, error } = await put('/api/v1/orgs/{orgId}/github-app-config', {
    params: { path: { orgId } },
    body: input
  });
  if (error) throw error;
  return data as unknown as GithubAppConfigSummary;
}
