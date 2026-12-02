import { z } from 'zod';

// `createApiKeySchema` — scope/provider refinement (a PROVIDER-scoped key requires a provider,
// PLATFORM-scoped doesn't).
//
// `BEDROCK` (the exact provider id — verified against `Provider.java`'s enum and
// `GET /api/v1/providers`'s catalog, which is what `../components/create-api-key-drawer.tsx`'s
// provider picker options come from) is the one provider whose credential isn't a single opaque
// string: `ChatModelFactoryImpl.parseBedrockCredentials` expects the stored, decrypted
// `api_keys.value` to be a JSON object `{accessKeyId, secretAccessKey, region}`. Rather than make
// the user hand-construct that JSON, the three `bedrock*` fields below back three real form fields
// shown in place of the single "Value" field when `provider === 'BEDROCK'`
// (`create-api-key-drawer.tsx` JSON.stringifies them into that exact shape at submit time) — so
// they're optional at the object level and required conditionally via `.refine`, mirroring how
// `plaintextValue` itself became conditionally-required (still required for every other provider,
// not required for BEDROCK, since BEDROCK's effective value is assembled from the three fields).
export const createApiKeySchema = z
  .object({
    scope: z.enum(['PLATFORM', 'PROVIDER']),
    provider: z.string().optional(),
    name: z.string().min(1, 'Name is required'),
    plaintextValue: z.string().optional(),
    bedrockAccessKeyId: z.string().optional(),
    bedrockSecretAccessKey: z.string().optional(),
    bedrockRegion: z.string().optional()
  })
  .refine((values) => values.scope !== 'PROVIDER' || !!values.provider, {
    message: 'Provider is required for provider-scoped keys',
    path: ['provider']
  })
  .refine((values) => values.provider === 'BEDROCK' || !!values.plaintextValue, {
    message: 'Value is required',
    path: ['plaintextValue']
  })
  .refine((values) => values.provider !== 'BEDROCK' || !!values.bedrockAccessKeyId, {
    message: 'Access Key ID is required',
    path: ['bedrockAccessKeyId']
  })
  .refine((values) => values.provider !== 'BEDROCK' || !!values.bedrockSecretAccessKey, {
    message: 'Secret Access Key is required',
    path: ['bedrockSecretAccessKey']
  })
  .refine((values) => values.provider !== 'BEDROCK' || !!values.bedrockRegion, {
    message: 'Region is required',
    path: ['bedrockRegion']
  });

export type CreateApiKeyFormValues = z.infer<typeof createApiKeySchema>;
