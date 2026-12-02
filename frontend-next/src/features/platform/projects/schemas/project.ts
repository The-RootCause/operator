import { z } from 'zod';

// `createProjectSchema`, tightened to the backend's own rule (`ProjectService.SLUG_PATTERN`): hyphen-separated runs,
// so a leading/trailing/double hyphen is caught here instead of as a server 400.
export const createProjectSchema = z.object({
  name: z.string().trim().min(1, 'Name is required'),
  slug: z
    .string()
    .trim()
    .min(1, 'Slug is required')
    .regex(/^[a-z0-9]+(?:-[a-z0-9]+)*$/, 'Lowercase letters, numbers and single hyphens only')
});

export type CreateProjectFormValues = z.infer<typeof createProjectSchema>;
