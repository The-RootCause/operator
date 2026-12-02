'use client';

// Real backend calls via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client`. Environment-scoped CRUD mirroring
// `environment-variables/api/service.ts`'s shape, but fully typed: unlike that area, this endpoint
// set (`GET/POST/PUT/DELETE /api/v1/environments/{envId}/webhooks[/{id}]`) IS present in the
// checked-in `openapi/platform.json` snapshot, so no `as any` escape hatch is needed here.

import { platformApi } from '@/lib/platform-api/typed-client';
import type {
  CreatedWebhookSubscription,
  WebhookEventType,
  WebhookSubscription
} from '@/types/platform';

export async function getWebhooks(envId: string): Promise<WebhookSubscription[]> {
  const { data, error } = await platformApi.GET('/api/v1/environments/{envId}/webhooks', {
    params: { path: { envId } }
  });
  if (error) throw error;
  return (data ?? []) as WebhookSubscription[];
}

export interface CreateWebhookInput {
  url: string;
  eventTypes: WebhookEventType[];
}

export async function createWebhook(
  envId: string,
  input: CreateWebhookInput
): Promise<CreatedWebhookSubscription> {
  const { data, error } = await platformApi.POST('/api/v1/environments/{envId}/webhooks', {
    params: { path: { envId } },
    body: input
  });
  if (error) throw error;
  return data as CreatedWebhookSubscription;
}

export interface UpdateWebhookInput {
  url: string;
  eventTypes: WebhookEventType[];
  enabled: boolean;
}

export async function updateWebhook(
  envId: string,
  id: string,
  input: UpdateWebhookInput
): Promise<WebhookSubscription> {
  const { data, error } = await platformApi.PUT('/api/v1/environments/{envId}/webhooks/{id}', {
    params: { path: { envId, id } },
    body: input
  });
  if (error) throw error;
  return data as WebhookSubscription;
}

/**
 * `POST /api/v1/environments/{envId}/webhooks/{id}/rotate-secret` — issues a new signing secret,
 * returned in plaintext only in this response (same `{summary, secret}` shape as create). Not in
 * the checked-in OpenAPI snapshot yet, so the verb is cast the same way
 * `../../traffic-splits/api/service.ts` does for its not-yet-generated endpoints.
 */
export async function rotateWebhookSecret(envId: string, id: string): Promise<CreatedWebhookSubscription> {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet.
  const post = platformApi.POST as any;
  const { data, error } = await post('/api/v1/environments/{envId}/webhooks/{id}/rotate-secret', {
    params: { path: { envId, id } }
  });
  if (error) throw error;
  return data as CreatedWebhookSubscription;
}

export async function deleteWebhook(envId: string, id: string): Promise<void> {
  const { error } = await platformApi.DELETE('/api/v1/environments/{envId}/webhooks/{id}', {
    params: { path: { envId, id } }
  });
  if (error) throw error;
}
