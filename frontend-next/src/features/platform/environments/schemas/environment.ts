import { z } from 'zod';

// `createEnvSchema` (the "new environment" form lives on the project overview page, not on the
// environment overview page itself — an environment doesn't exist yet at the point you're
// creating one).
export const createEnvironmentSchema = z.object({
  name: z.string().min(1, 'Name is required'),
  /** Required for a git-backed project; a gitless project omits it (the backend derives a virtual one). */
  branchName: z.string(),
  writeMode: z.enum(['DIRECT', 'PULL_REQUEST'])
});

/** `createEnvironmentSchema` for a git-backed project: the branch is required. */
export const createGitEnvironmentSchema = createEnvironmentSchema.extend({
  branchName: z.string().min(1, 'Branch name is required')
});

export type CreateEnvironmentFormValues = z.infer<typeof createEnvironmentSchema>;
