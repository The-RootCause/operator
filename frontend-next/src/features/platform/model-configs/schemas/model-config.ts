import { z } from 'zod';

// `modelConfigFormSchema`. `fallbackModelConfigId`/`maxRetries`/`retryInitialDelayMs`/
// `retryBackoffMultiplier` back the fallback-model-chain feature — a concurrent backend pass adds
// these fields directly onto `ModelConfig` (self-referential FK + save-time cycle-detection
// validation on `fallbackModelConfigId`); see `components/model-config-editor-drawer.tsx`'s
// header comment for the exact shape this was wired against.
export const modelConfigFormSchema = z.object({
  provider: z.string().min(1, 'Pick a provider'),
  modelName: z.string().min(1, 'Model name is required'),
  // Optional: empty derives one from the model name (create) / keeps the current one (edit).
  slug: z
    .string()
    .regex(/^$|^[a-z0-9]([a-z0-9-]{0,118}[a-z0-9])?$/, 'Lower-case letters, digits and hyphens only')
    .optional(),
  baseUrl: z.string().optional(),
  apiKeyId: z.string().optional(),
  plaintextApiKey: z.string().optional(),
  temperature: z
    .number({ error: 'Temperature is required' })
    .min(0, 'Must be ≥ 0')
    .max(2, 'Must be ≤ 2'),
  maxTokens: z
    .number({ error: 'Max tokens is required' })
    .int('Must be a whole number')
    .min(1, 'Must be ≥ 1'),
  // '' means "no fallback" — same empty-string-sentinel convention as `apiKeyId` above.
  fallbackModelConfigId: z.string().optional(),
  // Bounds mirror `ModelConfigQueryService.validateRetryConfig` exactly (`MAX_ALLOWED_RETRIES = 20`,
  // `MAX_ALLOWED_RETRY_INITIAL_DELAY_MS = 60_000`, `retryBackoffMultiplier >= 1.0`, no upper bound
  // enforced server-side for the multiplier — 10 here is just a sane UI cap) so a client-side
  // rejection reads the same as what a save would hit anyway, before a round-trip.
  maxRetries: z
    .number({ error: 'Max retries is required' })
    .int('Must be a whole number')
    .min(1, 'Must be ≥ 1')
    .max(20, 'Must be ≤ 20'),
  retryInitialDelayMs: z
    .number({ error: 'Initial retry delay is required' })
    .int('Must be a whole number')
    .min(0, 'Must be ≥ 0')
    .max(60_000, 'Must be ≤ 60000ms'),
  retryBackoffMultiplier: z
    .number({ error: 'Backoff multiplier is required' })
    .min(1, 'Must be ≥ 1')
    .max(10, 'Must be ≤ 10')
});

export type ModelConfigFormValues = z.infer<typeof modelConfigFormSchema>;

/**
 * Subset of `modelConfigFormSchema` for the quick-settings modal opened from an agent's own editor
 * (`agents/components/model-config-settings-modal.tsx`) — provider/API-key/fallback-model editing
 * stay out of scope there (see that file's header comment), so this only picks the fields it
 * actually renders. `.pick()` rather than a separately-maintained schema so the validation rules
 * (bounds, required-ness) can never drift from the full editor's.
 */
export const modelConfigQuickSettingsSchema = modelConfigFormSchema.pick({
  modelName: true,
  temperature: true,
  maxTokens: true,
  maxRetries: true,
  retryInitialDelayMs: true,
  retryBackoffMultiplier: true
});

export type ModelConfigQuickSettingsValues = z.infer<typeof modelConfigQuickSettingsSchema>;
