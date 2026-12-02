'use client';

// Real backend calls via the codegen'd, typed `openapi-fetch` client — see
// `@/lib/platform-api/typed-client` and `orgs/api/service.ts`'s comment for why. Endpoints:
// (`GET /orgs/{orgId}/projects`,
// `GET /projects/{projectId}`, `POST /orgs/{orgId}/projects`). The project overview page's
// environments grid reads `getEnvironments`/`environmentsQueryOptions` from
// `../../environments/api/{service,queries}.ts` instead of duplicating that call here.

import { platformApi } from '@/lib/platform-api/typed-client';
import type { GitWebhookRegistrationResult, Project } from '@/types/platform';

export async function getProjects(orgId: string): Promise<Project[]> {
  const { data, error } = await platformApi.GET('/api/v1/orgs/{orgId}/projects', {
    params: { path: { orgId } }
  });
  if (error) throw error;
  return (data ?? []) as Project[];
}

export async function getProject(projectId: string): Promise<Project> {
  const { data, error } = await platformApi.GET('/api/v1/projects/{projectId}', {
    params: { path: { projectId } }
  });
  if (error) throw error;
  return data as Project;
}

export interface CreateProjectInput {
  name: string;
  slug: string;
}

export async function createProject(orgId: string, input: CreateProjectInput): Promise<Project> {
  const { data, error } = await platformApi.POST('/api/v1/orgs/{orgId}/projects', {
    params: { path: { orgId } },
    body: input
  });
  if (error) throw error;
  return data as Project;
}

/** `POST /api/v1/projects/{projectId}/git-webhook` — re-registers a Gitea/GitLab push webhook (ADMIN). */
export async function reregisterGitWebhook(
  projectId: string
): Promise<GitWebhookRegistrationResult> {
  const { data, error } = await platformApi.POST('/api/v1/projects/{projectId}/git-webhook', {
    params: { path: { projectId } }
  });
  if (error) throw error;
  return data as GitWebhookRegistrationResult;
}
