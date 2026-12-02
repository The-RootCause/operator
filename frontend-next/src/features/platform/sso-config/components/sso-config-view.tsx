"use client";

/**
 * Settings → Single sign-on: a three-step setup — choose the protocol, copy the
 * values the customer's IdP needs, paste the IdP's details back — over the real contract
 * `GET/PUT /api/v1/orgs/{orgId}/sso-config` (OWNER only).
 *
 * The backend is plain Spring Security: each org's provider is an OAuth2/OIDC client registration
 * with a deterministic id `org-<orgSlug>-oidc` (`alias`/`registrationId` in the summary). Every
 * value shown for copying (redirect URI, SAML ACS/entity ID/metadata URL) comes from the summary's
 * `serviceProvider` block, built server-side from `platform.public-base-url`. Endpoints are
 * discovered from the issuer when the connection is saved; the "Advanced" overrides and the
 * optional internal IdP URL (`backchannelBaseUrl`) are only for IdPs discovery can't reach.
 *
 * SAML is shown as "Coming soon" (the backend rejects SAML saves). Gaps vs. the design: no provider
 * brand (Okta/Entra…) — the backend only knows the protocol; "Test sign-in" opens the real
 * `/auth/sso/<orgSlug>` flow; "Require SSO for everyone" isn't enforced, so it's omitted. The client
 * secret is never returned; leaving it blank on a reconfigure with the same client ID keeps it.
 * Step 3 is prefilled from the saved summary (issuer, client ID, internal URL, scopes, domains,
 * enabled, resolved endpoints), so an edit such as adding a domain doesn't mean retyping the IdP.
 */

import { Icons } from "@/components/icons";
import { BrandIcon } from "@/components/icons/brands";
import { Callout } from "@/components/platform/ds";
import { FieldGroup } from "@/components/ui/field";
import { organizationQueryOptions } from "@/features/platform/orgs/api/queries";
import { useAppForm } from "@/lib/form";
import { cn } from "@/lib/utils";
import { useQuery, useSuspenseQuery } from "@tanstack/react-query";
import * as React from "react";
import { toast } from "sonner";
import type { SsoProviderId } from "@/types/platform";
import { useSaveSsoConfig } from "../api/mutations";
import { ssoConfigQueryOptions } from "../api/queries";
import {
  ssoServiceProviderValues,
  ssoSourceSlug,
  ssoTestSignInUrl,
  type SsoConfigDetails,
} from "../api/service";
import {
  buildSsoConfigPayload,
  normalizeSsoDomains,
  ssoConfigFormSchema,
  ssoConfigFormValuesFromSummary,
} from "../schemas/sso-config";

const PROTOCOLS: Record<
  SsoProviderId,
  { label: string; app: string; description: string; comingSoon?: boolean }
> = {
  oidc: {
    label: "OpenID Connect",
    app: "OpenID Connect web app",
    description:
      "Okta, Microsoft Entra ID, Google Workspace, Keycloak, Gitea — any OIDC provider.",
  },
  saml: {
    label: "SAML 2.0",
    app: "SAML 2.0 app",
    description: "For providers that only speak SAML.",
    comingSoon: true,
  },
};

/** IdPs named in the OIDC card's description, shown as their logos (decorative; names are in the text). */
const OIDC_IDPS = ["OKTA", "ENTRA_ID", "GOOGLE_WORKSPACE", "KEYCLOAK", "GITEA"];

const STEPS = (p: SsoProviderId) => [
  { title: "Choose provider", sub: PROTOCOLS[p].label },
  {
    title: "Add our app to your IdP",
    sub: p === "oidc" ? "Copy 1 value" : "Copy 2 values",
  },
  {
    title: "Connect and test",
    sub:
      p === "oidc" ? "Paste client ID and secret" : "Paste the IdP's metadata",
  },
];

/** Status pill shown in the section header (top right). */
export function SsoStatusPill({ orgId }: { orgId: string }) {
  const { data } = useQuery(ssoConfigQueryOptions(orgId));
  if (!data) return null;
  const on = data.configured;
  return (
    <span
      className={cn(
        "inline-flex items-center gap-1.5 rounded-full px-2.5 py-[3px] text-xs",
        on ? "bg-success-soft text-success-text" : "bg-sidebar text-ink-2",
      )}
    >
      <span
        className={cn(
          "size-[7px] rounded-full",
          on ? "bg-success" : "bg-ink-5",
        )}
      />
      {on ? "Configured" : "Not configured"}
    </span>
  );
}

export function SsoConfigView({ orgId }: { orgId: string }) {
  const { data: ssoConfig } = useSuspenseQuery(ssoConfigQueryOptions(orgId));
  const { data: org } = useQuery(organizationQueryOptions(orgId));
  const configuredMode =
    ssoConfig.ssoMode === "saml" || ssoConfig.ssoMode === "oidc"
      ? ssoConfig.ssoMode
      : null;
  // SAML is "Coming soon": the only selectable protocol today is OIDC.
  const [provider, setProvider] = React.useState<SsoProviderId>("oidc");
  const [step, setStep] = React.useState(ssoConfig.configured ? 2 : 0);
  const [justSaved, setJustSaved] = React.useState(false);

  // Source slug: the real one once configured for this protocol, else the one the backend derives.
  const slug =
    ssoConfig.configured && configuredMode === provider && ssoConfig.alias
      ? ssoConfig.alias
      : org
        ? ssoSourceSlug(org.slug, provider)
        : null;
  const steps = STEPS(provider);

  return (
    <div className="flex flex-col gap-[18px]">
      <div className="flex flex-col gap-2.5 sm:flex-row">
        {steps.map((s, i) => {
          const done = i < step || (ssoConfig.configured && i < 2);
          const active = i === step;
          return (
            <button
              key={s.title}
              type="button"
              disabled={i > step && !ssoConfig.configured}
              onClick={() => setStep(i)}
              className={cn(
                "bg-card flex flex-1 items-center gap-2.5 rounded-tile border px-3.5 py-3 text-left text-body",
                active ? "border-primary border-[1.5px]" : "border-border",
                !active && !done && "text-ink-4",
              )}
            >
              <span
                className={cn(
                  "inline-flex size-6 shrink-0 items-center justify-center rounded-full text-xs",
                  active
                    ? "bg-primary text-primary-foreground font-semibold"
                    : done
                      ? "bg-success text-primary-foreground"
                      : "border-border-strong border",
                )}
              >
                {done && !active ? <Icons.check size={15} /> : i + 1}
              </span>
              <span className="flex min-w-0 flex-col">
                <b className="truncate font-semibold">{s.title}</b>
                <span
                  className={cn(
                    "truncate text-xs",
                    (active || done) && "text-ink-4",
                  )}
                >
                  {s.sub}
                </span>
              </span>
            </button>
          );
        })}
      </div>

      {step === 0 && (
        <ChooseProviderCard provider={provider} onChange={setProvider} />
      )}
      {step === 1 && (
        <CopyValuesCard provider={provider} slug={slug} summary={ssoConfig} />
      )}
      {step === 2 && (
        <ConnectCard
          // Remount on every saved revision so the form re-prefills from the fresh summary
          // (and the just-typed secret is dropped).
          key={`${provider}:${ssoConfig.updatedAt ?? "new"}`}
          orgId={orgId}
          provider={provider}
          summary={ssoConfig}
          configuredAlias={ssoConfig.configured ? ssoConfig.alias : null}
          configuredMode={configuredMode}
          orgSlug={org?.slug ?? null}
          fallbackDomains={org?.domain ? [org.domain] : []}
          justSaved={justSaved}
          onSaved={() => setJustSaved(true)}
        />
      )}

      <div className="flex justify-end gap-2">
        {step > 0 && (
          <button
            type="button"
            onClick={() => setStep(step - 1)}
            className="bg-card border-border-strong hover:bg-surface-subtle inline-flex h-[38px] shrink-0 items-center rounded-button border px-3.5 text-body font-medium whitespace-nowrap"
          >
            Back
          </button>
        )}
        {step < 2 ? (
          <button
            type="button"
            onClick={() => setStep(step + 1)}
            className="bg-primary text-primary-foreground hover:bg-primary-hover inline-flex h-[38px] shrink-0 items-center gap-1.5 rounded-button px-4 text-body font-medium whitespace-nowrap"
          >
            Continue
            <Icons.arrowRight size={17} />
          </button>
        ) : (
          <SaveButton />
        )}
      </div>
    </div>
  );
}

/** Rendered in the footer row; submits the step-3 form by id. Pending state is read off the DOM form. */
function SaveButton() {
  return (
    <button
      type="submit"
      form="sso-config-form"
      className="bg-primary text-primary-foreground hover:bg-primary-hover inline-flex h-[38px] shrink-0 items-center gap-1.5 rounded-button px-4 text-body font-medium whitespace-nowrap disabled:opacity-60"
    >
      Save connection
    </button>
  );
}

function CardHeader({
  icon,
  title,
  sub,
  action,
}: {
  icon: React.ReactNode;
  title: string;
  sub: string;
  action?: React.ReactNode;
}) {
  return (
    <div className="flex items-center gap-2.5">
      <span className="bg-primary-soft text-primary inline-flex size-8 shrink-0 items-center justify-center rounded-input">
        {icon}
      </span>
      <div className="flex min-w-0 flex-1 flex-col gap-0.5">
        <div className="text-ink text-title font-semibold">{title}</div>
        <div className="text-ink-3 text-meta">{sub}</div>
      </div>
      {action}
    </div>
  );
}

const CARD =
  "bg-card border-border flex flex-col gap-4 rounded-card border p-5";

function ChooseProviderCard({
  provider,
  onChange,
}: {
  provider: SsoProviderId;
  onChange: (p: SsoProviderId) => void;
}) {
  return (
    <div className={CARD}>
      <CardHeader
        icon={<Icons.sso size={18} />}
        title="How does your identity provider connect?"
        sub="Pick the protocol your IdP supports. OpenID Connect is simpler if both are available."
      />
      <div className="grid gap-2.5 md:grid-cols-2">
        {(Object.keys(PROTOCOLS) as SsoProviderId[]).map((p) => {
          const selected = p === provider;
          const comingSoon = PROTOCOLS[p].comingSoon === true;
          return (
            <button
              key={p}
              type="button"
              disabled={comingSoon}
              aria-disabled={comingSoon}
              onClick={() => !comingSoon && onChange(p)}
              className={cn(
                "flex items-start gap-2.5 rounded-tile border px-3.5 py-3 text-left",
                selected
                  ? "border-primary bg-primary-softer border-[1.5px]"
                  : "border-border",
                comingSoon
                  ? "cursor-not-allowed opacity-60"
                  : !selected && "hover:bg-surface-subtle",
              )}
            >
              <span
                className={cn(
                  "mt-0.5 inline-flex size-4 shrink-0 items-center justify-center rounded-full border",
                  selected ? "border-primary" : "border-border-strong",
                )}
              >
                {selected && (
                  <span className="bg-primary size-2 rounded-full" />
                )}
              </span>
              <span className="flex flex-col gap-0.5">
                <span className="text-ink flex items-center gap-2 text-body font-semibold">
                  {PROTOCOLS[p].label}
                  {comingSoon && (
                    <span className="bg-sidebar text-ink-3 rounded-badge px-1.5 py-px text-xs font-medium">
                      Coming soon
                    </span>
                  )}
                </span>
                <span className="text-ink-3 text-meta">
                  {PROTOCOLS[p].description}
                </span>
                {p === "oidc" && (
                  <span className="mt-1 flex items-center gap-1.5" aria-hidden>
                    {OIDC_IDPS.map((idp) => (
                      <BrandIcon key={idp} provider={idp} size={20} decorative />
                    ))}
                  </span>
                )}
              </span>
            </button>
          );
        })}
      </div>
    </div>
  );
}

function CopyField({ label, value }: { label: string; value: string | null }) {
  const [copied, setCopied] = React.useState(false);
  React.useEffect(() => {
    if (!copied) return;
    const t = setTimeout(() => setCopied(false), 1800);
    return () => clearTimeout(t);
  }, [copied]);
  return (
    <div className="flex flex-col gap-1.5">
      <div className="text-ink text-meta font-medium">{label}</div>
      <div className="flex gap-2">
        <div className="border-border-strong bg-surface-subtle text-ink flex h-[38px] min-w-0 flex-1 items-center rounded-input border px-3 font-mono text-meta">
          <span className="truncate">{value ?? "…"}</span>
        </div>
        <button
          type="button"
          disabled={!value}
          onClick={() => {
            if (!value) return;
            void navigator.clipboard.writeText(value).then(
              () => setCopied(true),
              () => toast.error("Couldn't copy to the clipboard."),
            );
          }}
          className={cn(
            "bg-card inline-flex h-[38px] shrink-0 items-center gap-1.5 rounded-input border px-3 text-meta font-medium",
            copied
              ? "border-success text-success"
              : "border-border-strong text-ink hover:bg-surface-subtle",
          )}
        >
          {copied ? <Icons.check size={16} /> : <Icons.copy size={16} />}
          {copied ? "Copied" : "Copy"}
        </button>
      </div>
    </div>
  );
}

function Fact({ label, value }: { label: string; value: string }) {
  return (
    <div className="bg-surface-sunken flex justify-between gap-3 rounded-input px-3 py-2.5">
      <span className="text-ink-3">{label}</span>
      <span className="text-ink font-mono">{value}</span>
    </div>
  );
}

function CopyValuesCard({
  provider,
  slug,
  summary,
}: {
  provider: SsoProviderId;
  slug: string | null;
  summary: Partial<SsoConfigDetails>;
}) {
  const values = slug
    ? ssoServiceProviderValues(provider, slug, summary)
    : null;
  return (
    <div className={CARD}>
      <CardHeader
        icon={<Icons.copy size={18} />}
        title={`In your identity provider, create an ${PROTOCOLS[provider].app} with these values`}
        sub={
          provider === "oidc"
            ? "Applications → New application → Web app · authorization code grant"
            : "Applications → Create app integration → SAML 2.0"
        }
      />
      {values ? (
        <>
          {values.copy.map((c) => (
            <CopyField key={c.label} label={c.label} value={c.value} />
          ))}
          <div className="grid grid-cols-2 gap-2.5 text-meta">
            {values.facts.map((f) => (
              <Fact key={f.label} label={f.label} value={f.value} />
            ))}
          </div>
        </>
      ) : (
        <CopyField label="Loading…" value={null} />
      )}
    </div>
  );
}

function ConnectCard({
  orgId,
  provider,
  summary,
  configuredAlias,
  configuredMode,
  orgSlug,
  fallbackDomains,
  justSaved,
  onSaved,
}: {
  orgId: string;
  provider: SsoProviderId;
  summary: Partial<SsoConfigDetails>;
  configuredAlias: string | null;
  configuredMode: SsoProviderId | null;
  orgSlug: string | null;
  fallbackDomains: string[];
  justSaved: boolean;
  onSaved: () => void;
}) {
  const saveSsoConfig = useSaveSsoConfig(orgId);
  // Prefilled from the saved configuration (everything but the secret, which is never returned).
  // Computed once per mount; the parent remounts this card when a save changes `updatedAt`.
  const [initialValues] = React.useState(() =>
    ssoConfigFormValuesFromSummary(summary, provider, fallbackDomains),
  );
  const sameProtocol = !!summary.configured && configuredMode === provider;
  const stored = sameProtocol
    ? {
        clientSecretSet: !!summary.clientSecretSet,
        clientId: summary.clientId ?? null,
      }
    : undefined;
  const form = useAppForm({
    defaultValues: initialValues,
    validators: { onSubmit: ssoConfigFormSchema(stored) },
    onSubmit: async ({ value }) => {
      await saveSsoConfig.mutateAsync(
        {
          providerId: value.providerId,
          config: buildSsoConfigPayload(
            value,
            sameProtocol ? initialValues : undefined,
          ),
          domains: normalizeSsoDomains(value.domains),
          enabled: value.enabled,
        },
        {
          onSuccess: () => {
            toast.success("Single sign-on connection saved");
            // The parent remounts this card from the fresh summary (new `updatedAt`), which also
            // drops the just-typed client secret.
            onSaved();
          },
          onError: () =>
            toast.error(
              "Couldn't save the SSO connection. Check the values and try again.",
            ),
        },
      );
    },
  });

  return (
    <div className={CARD}>
      <CardHeader
        icon={<Icons.plug size={18} />}
        title="Paste your identity provider's details"
        sub={
          provider === "oidc"
            ? "From the app you just created: its issuer, client ID and client secret. Endpoints are discovered."
            : "From your IdP's SAML metadata: the sign-on URL and signing certificate."
        }
        action={
          configuredAlias && orgSlug ? (
            <a
              href={ssoTestSignInUrl(orgSlug)}
              target="_blank"
              rel="noreferrer"
              className="text-primary hover:text-primary-hover flex items-center gap-1 text-meta font-medium"
            >
              <Icons.externalLink size={15} />
              Test sign-in
            </a>
          ) : undefined
        }
      />

      {configuredAlias && (
        <Callout tone="success" icon={<Icons.circleCheck size={16} />}>
          {justSaved ? "Saved. " : ""}Connected as{" "}
          <span className="font-mono">{configuredAlias}</span>
          {configuredMode && configuredMode !== provider
            ? `. Saving a ${PROTOCOLS[provider].label} connection replaces it.`
            : ". The saved settings are filled in below; the client secret is never shown, and leaving it blank keeps the stored one."}
        </Callout>
      )}

      <form
        id="sso-config-form"
        className="[&_input]:h-[38px] [&_label]:text-meta"
        onSubmit={(e) => {
          e.preventDefault();
          void form.handleSubmit();
        }}
      >
        <FieldGroup>
          <form.AppField
            name="issuer"
            children={(field) => (
              <field.TextField
                label="Issuer"
                required
                placeholder="https://idp.example.com"
                description="Endpoints are discovered from <issuer>/.well-known/openid-configuration when you save."
              />
            )}
          />
          <div className="grid gap-4 md:grid-cols-2">
            <form.AppField
              name="clientId"
              children={(field) => (
                <field.TextField label="Client ID" required />
              )}
            />
            <form.Subscribe
              selector={(s) => s.values.clientId}
              children={(clientId) => {
                const keepsSecret =
                  !!stored?.clientSecretSet &&
                  !!stored.clientId &&
                  stored.clientId === clientId?.trim();
                return (
                  <form.AppField
                    name="clientSecret"
                    children={(field) => (
                      <field.TextField
                        label="Client secret"
                        required={!keepsSecret}
                        type="password"
                        autoComplete="new-password"
                        placeholder={
                          keepsSecret ? "Set — leave blank to keep" : undefined
                        }
                        description={
                          stored?.clientSecretSet && !keepsSecret
                            ? "The client ID changed, so enter the new app's secret."
                            : undefined
                        }
                      />
                    )}
                  />
                );
              }}
            />
          </div>
          <form.AppField
            name="domains"
            mode="array"
            children={(field) => (
              <field.TagsField
                label="Email domains"
                placeholder="example.com — press Enter to add"
                description="Members whose email is on one of these domains are sent to your identity provider from the sign-in page. Empty uses the org's domain."
              />
            )}
          />
          <form.AppField
            name="backchannelBaseUrl"
            children={(field) => (
              <field.TextField
                label="Internal IdP URL (optional)"
                placeholder="http://gitea:3000"
                description="Only needed when the IdP runs on a Docker-internal host: the address the platform server uses to reach it, while browsers keep using the issuer URL."
              />
            )}
          />
          <details className="group">
            <summary className="text-ink-3 hover:text-ink flex cursor-pointer list-none items-center gap-1 text-meta font-medium">
              <Icons.chevronRight
                size={15}
                className="transition-transform group-open:rotate-90"
              />
              Advanced: scopes and endpoints
            </summary>
            <div className="mt-3 grid gap-4 md:grid-cols-2">
              <div className="md:col-span-2">
                <form.AppField
                  name="scopes"
                  children={(field) => (
                    <field.TextField
                      label="Scopes"
                      placeholder="openid profile email"
                      description="Space- or comma-separated. openid is always included."
                    />
                  )}
                />
              </div>
              <p className="text-ink-3 text-meta md:col-span-2">
                Endpoints are discovered from the issuer. The saved values are shown; change one to
                override it. Changing the issuer re-discovers any endpoint you didn't edit.
              </p>
              <form.AppField
                name="authorizationUrl"
                children={(field) => (
                  <field.TextField
                    label="Authorization URL"
                    placeholder="https://idp.example.com/oauth2/authorize"
                  />
                )}
              />
              <form.AppField
                name="tokenUrl"
                children={(field) => (
                  <field.TextField
                    label="Token URL"
                    placeholder="https://idp.example.com/oauth2/token"
                  />
                )}
              />
              <form.AppField
                name="userInfoUrl"
                children={(field) => (
                  <field.TextField
                    label="Userinfo URL"
                    placeholder="https://idp.example.com/userinfo"
                  />
                )}
              />
              <form.AppField
                name="jwksUrl"
                children={(field) => (
                  <field.TextField
                    label="JWKS URL"
                    placeholder="https://idp.example.com/jwks"
                  />
                )}
              />
            </div>
          </details>
          <form.AppField
            name="enabled"
            children={(field) => (
              <field.SwitchField
                label="Enabled"
                description="When off, the connection is kept but nobody can sign in with it."
              />
            )}
          />
        </FieldGroup>
      </form>

      <form.Subscribe
        selector={(s) => s.values.domains}
        children={(domains) => {
          const list = normalizeSsoDomains(domains);
          const effective = list.length ? list : fallbackDomains;
          return (
            <div className="text-ink-3 flex items-center gap-1.5 text-xs">
              <Icons.info size={15} className="text-ink-4 shrink-0" />
              {effective.length
                ? `Members with an ${effective.map((d) => `@${d}`).join(" / ")} email are sent to your identity provider from the sign-in page.`
                : "Add an email domain above (or set one under General) so the sign-in page sends members to your identity provider."}
            </div>
          );
        }}
      />
    </div>
  );
}
