'use client';

// Human handoff endpoints (`HandoffIntegrationController`, `ConversationHandoffController`). Not in
// the checked-in OpenAPI snapshot yet, so the verbs are cast the same way
// `../../webhooks/api/service.ts` does for its not-yet-generated rotate endpoint.

import { platformApi } from '@/lib/platform-api/typed-client';
import type {
  AgentHandoffSettings,
  HandoffIntegration,
  HandoffIntegrationInput,
  HandoffState,
  HandoffTestResult,
  IssuedHandoffIntegration
} from './types';

/* eslint-disable @typescript-eslint/no-explicit-any -- endpoints not in the generated spec yet. */
const api = platformApi as unknown as {
  GET: (path: string, init?: any) => Promise<{ data?: unknown; error?: unknown }>;
  POST: (path: string, init?: any) => Promise<{ data?: unknown; error?: unknown }>;
  PUT: (path: string, init?: any) => Promise<{ data?: unknown; error?: unknown }>;
  DELETE: (path: string, init?: any) => Promise<{ data?: unknown; error?: unknown }>;
};
/* eslint-enable @typescript-eslint/no-explicit-any */

const BASE = '/api/v1/projects/{projectId}/handoff-integrations';

async function unwrap<T>(promise: Promise<{ data?: unknown; error?: unknown }>): Promise<T> {
  const { data, error } = await promise;
  if (error) throw error;
  return data as T;
}

export function getHandoffIntegrations(projectId: string) {
  return unwrap<HandoffIntegration[]>(api.GET(BASE, { params: { path: { projectId } } })).then((d) => d ?? []);
}

export function createHandoffIntegration(projectId: string, input: HandoffIntegrationInput) {
  return unwrap<IssuedHandoffIntegration>(api.POST(BASE, { params: { path: { projectId } }, body: input }));
}

export function updateHandoffIntegration(projectId: string, id: string, input: HandoffIntegrationInput) {
  return unwrap<HandoffIntegration>(
    api.PUT(`${BASE}/{integrationId}`, { params: { path: { projectId, integrationId: id } }, body: input })
  );
}

export function rotateHandoffSecret(projectId: string, id: string) {
  return unwrap<IssuedHandoffIntegration>(
    api.POST(`${BASE}/{integrationId}/rotate-secret`, { params: { path: { projectId, integrationId: id } } })
  );
}

export function testHandoffIntegration(projectId: string, id: string) {
  return unwrap<HandoffTestResult>(
    api.POST(`${BASE}/{integrationId}/test`, { params: { path: { projectId, integrationId: id } } })
  );
}

export async function deleteHandoffIntegration(projectId: string, id: string): Promise<void> {
  const { error } = await api.DELETE(`${BASE}/{integrationId}`, { params: { path: { projectId, integrationId: id } } });
  if (error) throw error;
}

export function getAgentHandoffSettings(envId: string, agentId: string) {
  return unwrap<AgentHandoffSettings>(
    api.GET('/api/v1/environments/{envId}/agents/{agentId}/handoff-settings', { params: { path: { envId, agentId } } })
  );
}

export function updateAgentHandoffSettings(envId: string, agentId: string, allowHumanHandoff: boolean) {
  return unwrap<AgentHandoffSettings>(
    api.PUT('/api/v1/environments/{envId}/agents/{agentId}/handoff-settings', {
      params: { path: { envId, agentId } },
      body: { allowHumanHandoff }
    })
  );
}

export function getConversationHandoff(conversationId: string) {
  return unwrap<HandoffState>(api.GET('/api/v1/conversations/{id}/handoff', { params: { path: { id: conversationId } } }));
}

export function endConversationHandoff(conversationId: string) {
  return unwrap<{ state: HandoffState }>(
    api.POST('/api/v1/conversations/{id}/handoff/end', { params: { path: { id: conversationId } } })
  );
}
