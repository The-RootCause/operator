'use client';

// The project's utility model — the chat model platform helper calls use (transcript translation,
// contextual query rewrite). Backend `ProjectUtilityModelController`:
// `GET /api/v1/projects/{projectId}/utility-model` (MEMBER) and `PUT` (ADMIN) body
// `{modelConfigId: string | null}` — null = automatic (the project's cheapest NON-reasoning chat
// model). 400 `field: modelConfigId` when it isn't a chat model of the project. Typed through the
// generated spec; the response is narrowed to the real nullability below.

import { queryOptions, useMutation, useQueryClient } from '@tanstack/react-query';
import { platformApi } from '@/lib/platform-api/typed-client';

export interface UtilityModelView {
  /** The explicit setting; null = automatic. */
  configuredModelConfigId: string | null;
  /** What helper calls use right now (null = no usable chat model). */
  effectiveModelConfigId: string | null;
  effectiveModelName: string | null;
  /** True when the automatic choice is in effect (no setting, or the setting isn't usable). */
  automatic: boolean;
}

export async function getUtilityModel(projectId: string): Promise<UtilityModelView> {
  const { data, error } = await platformApi.GET('/api/v1/projects/{projectId}/utility-model', {
    params: { path: { projectId } }
  });
  if (error) throw error;
  return data as UtilityModelView;
}

export async function setUtilityModel(projectId: string, modelConfigId: string | null): Promise<UtilityModelView> {
  const { data, error } = await platformApi.PUT('/api/v1/projects/{projectId}/utility-model', {
    params: { path: { projectId } },
    body: { modelConfigId: modelConfigId ?? undefined }
  });
  if (error) throw error;
  return data as UtilityModelView;
}

export const utilityModelQueryOptions = (projectId: string) =>
  queryOptions({ queryKey: ['utility-model', projectId] as const, queryFn: () => getUtilityModel(projectId) });

export function useSetUtilityModel(projectId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (modelConfigId: string | null) => setUtilityModel(projectId, modelConfigId),
    onSuccess: (view) => queryClient.setQueryData(utilityModelQueryOptions(projectId).queryKey, view)
  });
}
