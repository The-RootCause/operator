'use client';

// Observability (OTLP export) endpoints. Not in the checked-in OpenAPI snapshot yet, so the verbs
// are cast the same way `../../handoff/api/service.ts` does.

import { platformApi } from '@/lib/platform-api/typed-client';
import type {
  ObservabilityDestination,
  ObservabilityDestinationInput,
  ObservabilityDraftTestInput,
  ObservabilityPreset,
  ObservabilityTestResult
} from './types';

/* eslint-disable @typescript-eslint/no-explicit-any -- endpoints not in the generated spec yet. */
const api = platformApi as unknown as {
  GET: (path: string, init?: any) => Promise<{ data?: unknown; error?: unknown }>;
  POST: (path: string, init?: any) => Promise<{ data?: unknown; error?: unknown }>;
  PUT: (path: string, init?: any) => Promise<{ data?: unknown; error?: unknown }>;
  DELETE: (path: string, init?: any) => Promise<{ data?: unknown; error?: unknown }>;
};
/* eslint-enable @typescript-eslint/no-explicit-any */

const BASE = '/api/v1/projects/{projectId}/observability-destinations';

async function unwrap<T>(promise: Promise<{ data?: unknown; error?: unknown }>): Promise<T> {
  const { data, error } = await promise;
  if (error) throw error;
  return data as T;
}

export function getObservabilityPresets() {
  return unwrap<ObservabilityPreset[]>(api.GET('/api/v1/observability/presets')).then((d) => d ?? []);
}

export function getObservabilityDestinations(projectId: string) {
  return unwrap<ObservabilityDestination[]>(api.GET(BASE, { params: { path: { projectId } } })).then((d) => d ?? []);
}

export function getObservabilityDestination(projectId: string, id: string) {
  return unwrap<ObservabilityDestination>(
    api.GET(`${BASE}/{destinationId}`, { params: { path: { projectId, destinationId: id } } })
  );
}

export function createObservabilityDestination(projectId: string, input: ObservabilityDestinationInput) {
  return unwrap<ObservabilityDestination>(api.POST(BASE, { params: { path: { projectId } }, body: input }));
}

export function updateObservabilityDestination(projectId: string, id: string, input: ObservabilityDestinationInput) {
  return unwrap<ObservabilityDestination>(
    api.PUT(`${BASE}/{destinationId}`, { params: { path: { projectId, destinationId: id } }, body: input })
  );
}

export async function deleteObservabilityDestination(projectId: string, id: string): Promise<void> {
  const { error } = await api.DELETE(`${BASE}/{destinationId}`, { params: { path: { projectId, destinationId: id } } });
  if (error) throw error;
}

/** Draft test of an UNSAVED payload: always 200 with a `testRunId` (400 on invalid fields). */
export function draftTestObservabilityDestination(projectId: string, input: ObservabilityDraftTestInput) {
  return unwrap<ObservabilityTestResult>(api.POST(`${BASE}/test`, { params: { path: { projectId } }, body: input }));
}

/** Test of a saved destination (list quick action); records `lastTest` on the row. */
export function testObservabilityDestination(projectId: string, id: string) {
  return unwrap<ObservabilityTestResult>(
    api.POST(`${BASE}/{destinationId}/test`, { params: { path: { projectId, destinationId: id } } })
  );
}
