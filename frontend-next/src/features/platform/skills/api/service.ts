'use client';

// Skills library — real backend calls via the typed `platformApi` client. None of these paths are in
// the checked-in OpenAPI snapshot yet (built in parallel with the backend), so every call goes
// through the same `as any` escape hatch `knowledge-bases/api/service.ts` uses, and the DTOs are
// hand-authored here.
//
//   GET    /environments/{envId}/skills                       SkillSummary[]   (404 = library unavailable)
//   GET    /environments/{envId}/skills/{skillId}             SkillDetail
//   POST   /environments/{envId}/skills                       SkillWriteRequest → 201 / 202 change result
//   PUT    /environments/{envId}/skills/{skillId}/changes     SkillWriteRequest + baseCommitSha → 200 / 202 / 409 STALE_BASE
//   DELETE /environments/{envId}/skills/{skillId}             200 / 202 / 409 STALE_BASE
//   POST   /environments/{envId}/skills/validate              { document } | SkillWriteRequest → SkillValidationResult
//   GET    /environments/{envId}/skills/{skillId}/tool-gaps   SkillToolGap[]
//   GET    /environments/{envId}/agents/{agentId}/skills      AgentSkillView[]
//
// A save is a git change proposal (direct commit, or a pull request on a protected branch); a
// stale base is the usual 409 `STALE_BASE` (`tools/api/service.ts`'s `isStaleBaseError`). A
// validation 400 is `{ errorCode: 'INVALID_SKILL', message, errors: SkillIssue[] }`.

import { platformApi } from '@/lib/platform-api/typed-client';
import { getHttpStatus } from '@/lib/platform-api/errors';
import type { SyncStatus } from '@/types/platform';

export interface SkillReference {
  name: string;
  content: string;
}

export interface SkillSummary {
  id: string;
  environmentId: string;
  slug: string;
  name: string;
  description: string;
  allowedTools: string[];
  referenceNames: string[];
  filePath: string;
  sourceCommitSha: string | null;
  sourceBlobSha: string | null;
  syncStatus: SyncStatus;
  pendingPrUrl: string | null;
  updatedAt: string;
}

export interface SkillDetail extends SkillSummary {
  body: string;
  /** Extra frontmatter keys besides name / description / allowed-tools. */
  frontmatter: Record<string, unknown>;
  references: SkillReference[];
}

export interface SkillWriteRequest {
  slug: string;
  name: string;
  description: string;
  body: string;
  allowedTools?: string[];
  frontmatter?: Record<string, unknown>;
  references?: SkillReference[];
}

export interface SkillIssue {
  path: string;
  message: string;
}

export interface SkillValidationResult {
  valid: boolean;
  errors: SkillIssue[];
  /** The parsed / normalized skill (slug derived from name when absent). */
  skill: SkillWriteRequest | null;
}

export interface SkillChangeResult {
  id?: string;
  syncStatus?: SyncStatus;
  sourceCommitSha?: string;
  sourceBlobSha?: string;
  pendingPrUrl?: string;
  prNumber?: number;
  branchName?: string;
}

export interface SkillToolGap {
  agentId: string;
  agentSlug: string;
  agentName: string;
  missingTools: string[];
}

export interface AgentSkillView {
  ref: string;
  slug: string | null;
  name: string;
  description: string;
  source: 'LIBRARY' | 'INLINE';
  found: boolean;
  missingTools: string[];
}

/** `{ errorCode: 'INVALID_SKILL', errors }` — the save was rejected with per-path issues. */
export function invalidSkillIssues(error: unknown): SkillIssue[] | null {
  if (!error || typeof error !== 'object') return null;
  const { errorCode, errors } = error as { errorCode?: unknown; errors?: unknown };
  if (errorCode !== 'INVALID_SKILL' || !Array.isArray(errors)) return null;
  return errors.filter(
    (e): e is SkillIssue =>
      !!e && typeof e === 'object' && typeof (e as SkillIssue).message === 'string'
  );
}

/**
 * The skills library (or the per-agent view) doesn't exist on this backend: a 404 (or a 405/501
 * from a backend that predates the endpoint). The UI hides skills affordances in that case.
 */
export function isSkillsUnavailableError(error: unknown): boolean {
  const status = getHttpStatus(error);
  return status === 404 || status === 405 || status === 501;
}

/* eslint-disable @typescript-eslint/no-explicit-any -- endpoints not in the generated spec yet, see header */
const GET = platformApi.GET as any;
const POST = platformApi.POST as any;
const PUT = platformApi.PUT as any;
const DELETE = platformApi.DELETE as any;
/* eslint-enable @typescript-eslint/no-explicit-any */

export async function getSkills(envId: string): Promise<SkillSummary[]> {
  const { data, error } = await GET('/api/v1/environments/{envId}/skills', {
    params: { path: { envId } }
  });
  if (error) throw error;
  return (data ?? []) as SkillSummary[];
}

export async function getSkill(envId: string, skillId: string): Promise<SkillDetail> {
  const { data, error } = await GET('/api/v1/environments/{envId}/skills/{skillId}', {
    params: { path: { envId, skillId } }
  });
  if (error) throw error;
  const detail = data as SkillDetail;
  return {
    ...detail,
    allowedTools: detail.allowedTools ?? [],
    referenceNames: detail.referenceNames ?? [],
    frontmatter: detail.frontmatter ?? {},
    references: detail.references ?? [],
    body: detail.body ?? ''
  };
}

export async function createSkill(
  envId: string,
  request: SkillWriteRequest
): Promise<SkillChangeResult> {
  const { data, error } = await POST('/api/v1/environments/{envId}/skills', {
    params: { path: { envId } },
    body: request
  });
  if (error) throw error;
  return (data ?? {}) as SkillChangeResult;
}

export interface SaveSkillInput extends SkillWriteRequest {
  /** The loaded skill's `sourceBlobSha` ('' when null) — optimistic-concurrency base. */
  baseCommitSha: string;
}

export async function saveSkill(
  envId: string,
  skillId: string,
  input: SaveSkillInput
): Promise<SkillChangeResult> {
  const { data, error } = await PUT('/api/v1/environments/{envId}/skills/{skillId}/changes', {
    params: { path: { envId, skillId } },
    body: input
  });
  if (error) throw error;
  return (data ?? {}) as SkillChangeResult;
}

export async function deleteSkill(envId: string, skillId: string): Promise<SkillChangeResult> {
  const { data, error } = await DELETE('/api/v1/environments/{envId}/skills/{skillId}', {
    params: { path: { envId, skillId } }
  });
  if (error) throw error;
  return (data ?? {}) as SkillChangeResult;
}

/** Validates (and parses) a whole SKILL.md document, or a structured request. */
export async function validateSkill(
  envId: string,
  body: { document: string } | SkillWriteRequest
): Promise<SkillValidationResult> {
  const { data, error } = await POST('/api/v1/environments/{envId}/skills/validate', {
    params: { path: { envId } },
    body
  });
  if (error) throw error;
  const result = (data ?? {}) as Partial<SkillValidationResult>;
  return { valid: !!result.valid, errors: result.errors ?? [], skill: result.skill ?? null };
}

export async function getSkillToolGaps(envId: string, skillId: string): Promise<SkillToolGap[]> {
  const { data, error } = await GET('/api/v1/environments/{envId}/skills/{skillId}/tool-gaps', {
    params: { path: { envId, skillId } }
  });
  if (error) throw error;
  return (data ?? []) as SkillToolGap[];
}

export async function getAgentSkills(envId: string, agentId: string): Promise<AgentSkillView[]> {
  const { data, error } = await GET('/api/v1/environments/{envId}/agents/{agentId}/skills', {
    params: { path: { envId, agentId } }
  });
  if (error) throw error;
  return (data ?? []) as AgentSkillView[];
}
