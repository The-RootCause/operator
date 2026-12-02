import { z } from 'zod';

// Create/edit form schema. `url` must be an absolute http(s) URL — the same syntax rule the backend
// enforces (`WebhookUrlPolicy`), which additionally refuses private/loopback/metadata targets and
// returns that as a `{field: "url", message}` 400 the form shows inline. `eventTypes` needs at
// least one selection.
export const createWebhookSchema = z.object({
  url: z
    .string()
    .trim()
    .min(1, 'Enter the endpoint URL')
    .pipe(z.url({ protocol: /^https?$/, error: 'Enter a valid http:// or https:// URL' })),
  eventTypes: z.array(z.string()).min(1, 'Select at least one event')
});

export type CreateWebhookFormValues = z.input<typeof createWebhookSchema>;
