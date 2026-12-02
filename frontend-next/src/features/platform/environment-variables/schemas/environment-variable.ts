import { z } from 'zod';
import { VARIABLE_TYPES } from '../lib/variable-schema';

// `key` is only editable on create — like `tools/schemas/tool.ts`'s `name` (used once to derive a
// slug), a variable's key identifies it going forward, so the edit drawer never changes it.
// `type`, `isSecret` and `description` are the key's declaration in `variables.yaml`; `value` is
// stored per environment.
export const environmentVariableFormSchema = z.object({
  key: z
    .string()
    .min(1, 'Key is required')
    .regex(/^[A-Za-z_][A-Za-z0-9_]*$/, 'Use letters, numbers, and underscores only, starting with a letter or underscore'),
  value: z.string(),
  isSecret: z.boolean(),
  type: z.enum(VARIABLE_TYPES),
  description: z.string().max(500, 'Keep the description under 500 characters')
});

export type EnvironmentVariableFormValues = z.infer<typeof environmentVariableFormSchema>;
