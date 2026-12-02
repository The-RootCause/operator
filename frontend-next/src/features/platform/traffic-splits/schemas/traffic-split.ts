import { z } from 'zod';

// Backs the "New rule"/edit drawer in `../components/traffic-splits-view.tsx` — same client-side
// bounds the backend already enforces server-side (`percentage` 0-100, `targetEnvironmentId`
// required; the backend additionally 400s if it equals the source or isn't a real environment,
// left to the API call to surface via the mutation's `onError` toast).
export const trafficSplitFormSchema = z.object({
  targetEnvironmentId: z.string().min(1, 'Target environment is required'),
  percentage: z.number().min(0).max(100),
  enabled: z.boolean()
});

export type TrafficSplitFormValues = z.infer<typeof trafficSplitFormSchema>;
