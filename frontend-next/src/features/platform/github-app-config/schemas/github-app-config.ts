import { z } from 'zod';
import type { SaveGithubAppConfigInput } from '../api/service';

/**
 * The private key AND webhook secret are both only required the FIRST time an org configures its
 * own GitHub App — on a reconfigure, leaving either blank means "keep what's already stored" (the
 * PUT DTO's `privateKeyPem?`/`webhookSecret?` are optional specifically for this). Verified
 * directly against `GitHubAppConfigService.upsert` (real, landed backend): it throws
 * `IllegalArgumentException` for a blank `privateKeyPem` OR a blank `webhookSecret` when no config
 * row exists yet for the org — webhookSecret is NOT "optional forever" the way an env var's
 * `is_secret` field can be, it's only optional once a row already exists. `isReconfigure` (true
 * once a config row already exists for this org) drives which schema variant applies, same shape
 * as `sso-config`'s `ssoConfigFormSchema` branching on `providerId`.
 */
export function createGithubAppConfigFormSchema(isReconfigure: boolean) {
  return z.object({
    appId: z
      .string()
      .trim()
      .min(1, 'Required')
      .regex(/^\d+$/, 'App ID must be numeric — the number shown under "About" on your GitHub App settings page'),
    privateKeyPem: isReconfigure
      ? z.string().optional()
      : z.string().trim().min(1, 'Required for first-time setup'),
    webhookSecret: isReconfigure
      ? z.string().optional()
      : z.string().trim().min(1, 'Required for first-time setup')
  });
}

export type GithubAppConfigFormValues = z.infer<ReturnType<typeof createGithubAppConfigFormSchema>>;

export const EMPTY_GITHUB_APP_CONFIG_FORM_VALUES: GithubAppConfigFormValues = {
  appId: '',
  privateKeyPem: '',
  webhookSecret: ''
};

/** Blank private key / webhook secret fields mean "leave unchanged" — never send an empty string, send `undefined`. */
export function buildGithubAppConfigPayload(values: GithubAppConfigFormValues): SaveGithubAppConfigInput {
  return {
    appId: values.appId.trim(),
    privateKeyPem: values.privateKeyPem?.trim() ? values.privateKeyPem.trim() : undefined,
    webhookSecret: values.webhookSecret?.trim() ? values.webhookSecret.trim() : undefined
  };
}
