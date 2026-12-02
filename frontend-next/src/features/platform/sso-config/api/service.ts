"use client";

// Real backend calls via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client` and `../../orgs/api/service.ts`'s comment for why.
// Endpoints: `GET/PUT /orgs/{orgId}/sso-config`.

import { platformApi } from "@/lib/platform-api/typed-client";
import type { SsoConfigSummary, SsoProviderId } from "@/types/platform";

export async function getSsoConfig(
  orgId: string,
): Promise<SsoConfigSummary & SsoConfigDetails> {
  const { data, error } = await platformApi.GET(
    "/api/v1/orgs/{orgId}/sso-config",
    {
      params: { path: { orgId } },
    },
  );
  if (error) throw error;
  return data as unknown as SsoConfigSummary & SsoConfigDetails;
}

/**
 * `PUT` body. `config` keys (OIDC): `issuer`, `clientId`, `clientSecret` (omit to keep the stored
 * one), optional `scopes`, `backchannelBaseUrl`, and endpoint overrides `authorizationUrl`/`tokenUrl`/
 * `userInfoUrl`/`jwksUrl` (normally discovered from the issuer). `domains`: email domains routed to
 * this provider by SSO discovery (defaults to the org domain).
 */
export interface SaveSsoConfigInput {
  providerId: SsoProviderId;
  config: Record<string, unknown>;
  domains?: string[];
  enabled?: boolean;
}

export async function saveSsoConfig(
  orgId: string,
  input: SaveSsoConfigInput,
): Promise<SsoConfigSummary & SsoConfigDetails> {
  const { data, error } = await platformApi.PUT(
    "/api/v1/orgs/{orgId}/sso-config",
    {
      params: { path: { orgId } },
      // `SsoConfigRequest.config`'s generated type is `{[key: string]: Record<string, never>}` —
      // springdoc can't describe a `Map<String, Object>` any more precisely than an empty object per
      // key, which doesn't match the real string-valued config keys (URLs, certs, secrets) this
      // actually sends. Cast at the call site rather than lying about the shape in `SaveSsoConfigInput`.
      body: input as unknown as {
        providerId: string;
        config: Record<string, Record<string, never>>;
      },
    },
  );
  if (error) throw error;
  return data as unknown as SsoConfigSummary & SsoConfigDetails;
}

/**
 * Extra fields the Spring-Security-native backend returns on `GET/PUT /orgs/{orgId}/sso-config`
 * (on top of the legacy `configured/alias/ssoMode`). Declared here until the generated OpenAPI
 * types are regenerated. Never contains the client secret (`clientSecretSet` says if one is stored).
 * `serviceProvider` is ALWAYS present (also before anything is configured) and holds the values the
 * customer pastes into their IdP, built server-side from `platform.public-base-url`.
 */
export interface SsoConfigDetails {
  configured: boolean;
  alias: string | null; // = registrationId
  ssoMode: SsoProviderId | null;
  kind?: "OIDC" | "SAML" | null;
  registrationId?: string | null;
  enabled?: boolean;
  issuer?: string | null;
  clientId?: string | null;
  clientSecretSet?: boolean;
  domains?: string[];
  endpoints?: {
    authorizationUri: string;
    tokenUri: string;
    userInfoUri: string | null;
    jwkSetUri: string;
  } | null;
  backchannelBaseUrl?: string | null;
  loginUrl?: string; // `/auth/sso/<orgSlug>`
  serviceProvider?: {
    oidc: { registrationId: string; redirectUri: string; scopes: string[] };
    saml: {
      registrationId: string;
      entityId: string;
      acsUrl: string;
      metadataUrl: string;
      supported: boolean;
    };
  };
  updatedAt?: string | null;
}

export interface SsoServiceProviderValues {
  copy: { label: string; value: string }[];
  facts: { label: string; value: string }[];
}

/** Registration id the backend derives (`org-<orgSlug>-<providerId>`); `alias` echoes it once configured. */
export function ssoSourceSlug(
  orgSlug: string,
  providerId: SsoProviderId,
): string {
  return `org-${orgSlug}-${providerId}`;
}

/**
 * Values the customer pastes into their IdP. Prefer passing the fetched summary: its
 * `serviceProvider` block is the backend's source of truth. Without it, the same URLs are derived
 * from this app's own origin (the browser-facing origin IS `platform.public-base-url`) using Spring
 * Security's fixed routes — `/login/oauth2/code/<registrationId>` (OIDC) and
 * `/login/saml2/sso/<registrationId>` + `/saml2/service-provider-metadata/<registrationId>` (SAML).
 */
export function ssoServiceProviderValues(
  providerId: SsoProviderId,
  registrationId: string,
  summary?: Partial<SsoConfigDetails> | null,
): SsoServiceProviderValues {
  const origin = typeof window !== "undefined" ? window.location.origin : "";
  const sp = summary?.serviceProvider;
  if (providerId === "oidc") {
    const redirectUri =
      sp?.oidc.redirectUri ?? `${origin}/login/oauth2/code/${registrationId}`;
    const scopes = sp?.oidc.scopes ?? ["openid", "profile", "email"];
    return {
      copy: [{ label: "Redirect URI (callback URL)", value: redirectUri }],
      facts: [
        { label: "Scopes", value: scopes.join(", ") },
        { label: "PKCE", value: "S256" },
        { label: "Client authentication", value: "client_secret_basic" },
      ],
    };
  }
  const metadataUrl =
    sp?.saml.metadataUrl ??
    `${origin}/saml2/service-provider-metadata/${registrationId}`;
  return {
    copy: [
      {
        label: "Single sign-on URL (ACS)",
        value: sp?.saml.acsUrl ?? `${origin}/login/saml2/sso/${registrationId}`,
      },
      {
        label: "Audience URI (SP Entity ID)",
        value: sp?.saml.entityId ?? metadataUrl,
      },
      { label: "SP metadata URL", value: metadataUrl },
    ],
    facts: [
      { label: "Binding", value: "HTTP-POST" },
      // SAML login isn't implemented in the backend yet; a SAML save is rejected with 400.
      {
        label: "Status",
        value: sp && !sp.saml.supported ? "SAML not supported yet" : "SAML 2.0",
      },
    ],
  };
}

/** Where a browser starts this org's SSO login (platform-api `/auth/sso/{orgSlug}`). */
export function ssoTestSignInUrl(orgSlug: string): string {
  return `/auth/sso/${orgSlug}`;
}
