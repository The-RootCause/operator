'use client';

// Definition types — the backend's registry of git-backed definition kinds (agents, tools,
// knowledge, functions, skills, plus the environment-level singleton files `state/variables.yaml`,
// `variables.yaml` and `project.yaml`): where each lives in the repo and which files belong to it. Not in
// the generated OpenAPI snapshot yet, so the call goes through the same `as any` escape hatch
// `knowledge-bases/api/service.ts` uses.
//
//   GET /api/v1/definition-types   DefinitionType[]

import { platformApi } from '@/lib/platform-api/typed-client';

export type DefinitionTypeKey =
  | 'agent'
  | 'tool'
  | 'knowledgeBase'
  | 'function'
  | 'skill'
  | 'stateVariables'
  | 'variables'
  | 'project';

export interface DefinitionType {
  key: DefinitionTypeKey;
  /** `ForkSnapshotEntityType` name — lower-cased it is the gitless merge preview's type label. */
  snapshotType:
    | 'AGENT'
    | 'TOOL'
    | 'KNOWLEDGE_BASE'
    | 'FUNCTION'
    | 'SKILL'
    | 'STATE_VARIABLES'
    | 'VARIABLES'
    | 'PROJECT';
  /** Empty for a root-level singleton file (`variables.yaml`, `project.yaml`). */
  directory: string;
  fileName: string;
  label: string;
  pluralLabel: string;
  /** Java-style regex (also valid JS) matching every repo file of this type. */
  pathPattern: string;
}

/* eslint-disable @typescript-eslint/no-explicit-any -- endpoint not in the generated spec yet, see header */
const GET = platformApi.GET as any;
/* eslint-enable @typescript-eslint/no-explicit-any */

export async function getDefinitionTypes(): Promise<DefinitionType[]> {
  const { data, error } = await GET('/api/v1/definition-types', {});
  if (error) throw error;
  return (data ?? []) as DefinitionType[];
}
