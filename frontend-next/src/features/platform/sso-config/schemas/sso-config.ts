import { z } from "zod";
import type { SsoConfigDetails } from "../api/service";

// A flat form covering both protocols, with only the fields the selected protocol actually needs required.
const ssoConfigFormObject = z.object({
  providerId: z.enum(["saml", "oidc"]),
  // SAML
  singleSignOnServiceUrl: z.string().optional(),
  entityId: z.string().optional(),
  signingCertificate: z.string().optional(),
  // OIDC
  authorizationUrl: z.string().optional(),
  tokenUrl: z.string().optional(),
  clientId: z.string().optional(),
  clientSecret: z.string().optional(),
  issuer: z.string().optional(),
  // Optional: the backend discovers every endpoint from `<issuer>/.well-known/openid-configuration`
  // when the config is saved; any of these overrides discovery.
  userInfoUrl: z.string().optional(),
  jwksUrl: z.string().optional(),
  // Optional public/internal split: origin the BACKEND uses to reach the IdP when the public issuer
  // isn't reachable from it (local Docker: issuer http://localhost:23001/, backchannel http://gitea:3000).
  backchannelBaseUrl: z.string().optional(),
  // Comma/space separated; the backend defaults to `openid profile email` when blank and always
  // adds `openid`. Sent on every save — omitting it would silently reset custom scopes.
  scopes: z.string().optional(),
  // Email domains routed to this provider by SSO discovery (empty → the org's own domain).
  domains: z.array(z.string()),
  enabled: z.boolean(),
});

export type SsoConfigFormValues = z.infer<typeof ssoConfigFormObject>;

/**
 * What's already stored server-side and affects validation: a stored client secret is kept when
 * the secret is left blank AND the client ID is unchanged (`OrgSsoConfigService.configure`).
 */
export interface StoredSsoSecret {
  clientSecretSet: boolean;
  clientId: string | null;
}

export function ssoConfigFormSchema(stored?: StoredSsoSecret) {
  return ssoConfigFormObject.superRefine((data, ctx) => {
    const secretKept =
      !!stored?.clientSecretSet &&
      !!stored.clientId &&
      stored.clientId === data.clientId?.trim();
    const required =
      data.providerId === "saml"
        ? // `entityId` is optional: it would override the SP entity ID (SAML isn't implemented in the backend yet),
          // which otherwise defaults to the source's metadata URL shown in step 2.
          (["singleSignOnServiceUrl", "signingCertificate"] as const)
        : // Endpoints are discovered from the issuer; only these are needed.
          secretKept
          ? (["clientId", "issuer"] as const)
          : (["clientId", "clientSecret", "issuer"] as const);
    for (const field of required) {
      if (!data[field] || data[field]!.trim().length === 0) {
        ctx.addIssue({
          code: "custom",
          path: [field],
          message:
            field === "clientSecret" && stored?.clientSecretSet
              ? "Required — the client ID changed, so the stored secret can't be reused"
              : "Required",
        });
      }
    }
  });
}

export const EMPTY_SSO_CONFIG_FORM_VALUES: SsoConfigFormValues = {
  providerId: "oidc",
  singleSignOnServiceUrl: "",
  entityId: "",
  signingCertificate: "",
  authorizationUrl: "",
  tokenUrl: "",
  clientId: "",
  clientSecret: "",
  issuer: "",
  userInfoUrl: "",
  jwksUrl: "",
  backchannelBaseUrl: "",
  scopes: "",
  domains: [],
  enabled: true,
};

/**
 * Prefills the form from `GET /sso-config`: everything except the client secret, which the backend
 * never returns (`clientSecretSet` only says one is stored). Endpoints are the RESOLVED ones
 * (discovered or overridden at save time — the backend stores only the result, not which was which).
 */
export function ssoConfigFormValuesFromSummary(
  summary: Partial<SsoConfigDetails>,
  providerId: SsoConfigFormValues["providerId"],
  fallbackDomains: string[],
): SsoConfigFormValues {
  const sameProtocol = summary.configured && summary.ssoMode === providerId;
  const scopes = summary.serviceProvider?.oidc.scopes ?? [];
  if (!sameProtocol) {
    return {
      ...EMPTY_SSO_CONFIG_FORM_VALUES,
      providerId,
      scopes: scopes.join(" "),
      domains: summary.domains?.length ? summary.domains : fallbackDomains,
    };
  }
  return {
    ...EMPTY_SSO_CONFIG_FORM_VALUES,
    providerId,
    issuer: summary.issuer ?? "",
    clientId: summary.clientId ?? "",
    clientSecret: "",
    backchannelBaseUrl: summary.backchannelBaseUrl ?? "",
    authorizationUrl: summary.endpoints?.authorizationUri ?? "",
    tokenUrl: summary.endpoints?.tokenUri ?? "",
    userInfoUrl: summary.endpoints?.userInfoUri ?? "",
    jwksUrl: summary.endpoints?.jwkSetUri ?? "",
    scopes: scopes.join(" "),
    domains: summary.domains?.length ? summary.domains : fallbackDomains,
    enabled: summary.enabled ?? true,
  };
}

const trim = (v: string | undefined) => v?.trim() ?? "";

type EndpointKey = "authorizationUrl" | "tokenUrl" | "userInfoUrl" | "jwksUrl";
const ENDPOINT_KEYS: EndpointKey[] = [
  "authorizationUrl",
  "tokenUrl",
  "userInfoUrl",
  "jwksUrl",
];

/**
 * Maps the flat form values down to the `config` key names the backend's SSO endpoint accepts
 * (OrgSsoConfigService). Blank optional fields are omitted so discovery fills them in; a blank
 * client secret is omitted so the stored one is kept.
 *
 * `initial` = the prefilled values. Prefilled endpoints are re-sent unchanged (that reproduces the
 * stored state exactly, and keeps working for IdPs that discovery can't reach), EXCEPT when the
 * issuer or internal URL changed: then untouched prefilled endpoints are dropped so the backend
 * re-discovers them from the new issuer instead of keeping the old IdP's endpoints.
 * NOTE: SAML is not implemented in the backend yet — a SAML save returns 400.
 */
export function buildSsoConfigPayload(
  values: SsoConfigFormValues,
  initial?: SsoConfigFormValues,
): Record<string, unknown> {
  if (values.providerId === "saml") {
    return {
      singleSignOnServiceUrl: values.singleSignOnServiceUrl,
      entityId: values.entityId,
      signingCertificate: values.signingCertificate,
    };
  }
  const idpMoved =
    !!initial &&
    (trim(initial.issuer) !== trim(values.issuer) ||
      trim(initial.backchannelBaseUrl) !== trim(values.backchannelBaseUrl));
  const endpoints: Record<string, string> = {};
  for (const key of ENDPOINT_KEYS) {
    const v = trim(values[key]);
    if (!v) continue;
    if (idpMoved && v === trim(initial?.[key])) continue;
    endpoints[key] = v;
  }
  const secret = values.clientSecret ?? "";
  const scopes = trim(values.scopes);
  const backchannel = trim(values.backchannelBaseUrl);
  return {
    issuer: trim(values.issuer),
    clientId: trim(values.clientId),
    ...(secret.trim() ? { clientSecret: secret } : {}),
    ...(scopes ? { scopes } : {}),
    ...(backchannel ? { backchannelBaseUrl: backchannel } : {}),
    ...endpoints,
  };
}

/** `domains` for the PUT body: trimmed, `@` stripped, de-duplicated (the backend normalizes too). */
export function normalizeSsoDomains(domains: string[]): string[] {
  const out: string[] = [];
  for (const d of domains) {
    const v = d.trim().toLowerCase().replace(/^@/, "");
    if (v && !out.includes(v)) out.push(v);
  }
  return out;
}
