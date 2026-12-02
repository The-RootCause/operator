/**
 * Turns `MergePreviewResult.changedFiles` (a flat `string[]`) into typed per-resource rows for the
 * merge preview's "Changed resources" list. Two real wire formats exist, depending on which backend engine
 * answered the preview (see `EnvironmentMergeQueryService`):
 *
 * - **Gitless** (`GitlessDiffService.describe`): `"<type>/<slug> (<ACTION>)"`, where type is the
 *   lower-cased `ForkSnapshotEntityType` (`agent` | `tool` | `knowledge_base` | `function` |
 *   `skill`) and ACTION is `ADDED` | `MODIFIED` | `DELETED` | `CONFLICT`.
 * - **Git-backed** (provider compare API): plain repo file paths, e.g. `agents/<slug>/agent.yaml`,
 *   `functions/<slug>/function.yaml`, `skills/<slug>/SKILL.md`, `skills/<slug>/references/x.md`.
 *   Which directory/file belongs to which kind comes from `GET /definition-types` (each type's
 *   `pathPattern`), with `STATIC_DEFINITION_TYPES` as the fallback. Several files of one resource
 *   (a skill's SKILL.md and its references) collapse into ONE row keyed `<directory>/<slug>`. No
 *   per-file action is available on this path, so `action` is `null` there.
 *
 * Singleton types (one file per environment: `state/variables.yaml`, `variables.yaml`,
 * `project.yaml`) produce ONE row each, keyed by the file path, with the type key as slug — the
 * same slug the gitless engine reports (`variables/variables (MODIFIED)`).
 *
 * Anything unrecognised is kept as an `other` row with the raw label — never dropped.
 */
import type {
  DefinitionType,
  DefinitionTypeKey
} from '@/features/platform/definition-types/api/service';

export type ResourceKind = DefinitionTypeKey | 'other';
export type ResourceAction = 'ADDED' | 'MODIFIED' | 'DELETED' | 'CONFLICT';

export interface ChangedResource {
  key: string;
  kind: ResourceKind;
  slug: string;
  action: ResourceAction | null;
  raw: string;
  /** Display name for a singleton row (the type's label, e.g. "Variables"); unset for per-entity rows. */
  label?: string;
}

/** Used until (or when) `GET /definition-types` can't answer — mirrors the backend registry. */
export const STATIC_DEFINITION_TYPES: DefinitionType[] = [
  {
    key: 'agent',
    snapshotType: 'AGENT',
    directory: 'agents',
    fileName: 'agent.yaml',
    label: 'Agent',
    pluralLabel: 'Agents',
    pathPattern: '^agents/[^/]+/agent\\.yaml$'
  },
  {
    key: 'tool',
    snapshotType: 'TOOL',
    directory: 'tools',
    fileName: 'tool.yaml',
    label: 'Tool',
    pluralLabel: 'Tools',
    pathPattern: '^tools/[^/]+/tool\\.yaml$'
  },
  {
    key: 'knowledgeBase',
    snapshotType: 'KNOWLEDGE_BASE',
    directory: 'knowledge',
    fileName: 'kb.yaml',
    label: 'Knowledge base',
    pluralLabel: 'Knowledge',
    pathPattern: '^knowledge/[^/]+/kb\\.yaml$'
  },
  {
    key: 'function',
    snapshotType: 'FUNCTION',
    directory: 'functions',
    fileName: 'function.yaml',
    label: 'Function',
    pluralLabel: 'Functions',
    pathPattern: '^functions/[^/]+/function\\.yaml$'
  },
  {
    key: 'skill',
    snapshotType: 'SKILL',
    directory: 'skills',
    fileName: 'SKILL.md',
    label: 'Skill',
    pluralLabel: 'Skills',
    pathPattern: '^skills/[^/]+/(SKILL\\.md|references/[^/]+\\.md)$'
  },
  {
    key: 'stateVariables',
    snapshotType: 'STATE_VARIABLES',
    directory: 'state',
    fileName: 'variables.yaml',
    label: 'State variables',
    pluralLabel: 'State variables',
    pathPattern: '^state/variables\\.yaml$'
  },
  {
    key: 'variables',
    snapshotType: 'VARIABLES',
    directory: '',
    fileName: 'variables.yaml',
    label: 'Variables',
    pluralLabel: 'Variables',
    pathPattern: '^variables\\.yaml$'
  },
  {
    key: 'project',
    snapshotType: 'PROJECT',
    directory: '',
    fileName: 'project.yaml',
    label: 'Project settings',
    pluralLabel: 'Project settings',
    pathPattern: '^project\\.yaml$'
  }
];

/** Definition types backed by exactly one environment-level file (no per-entity slug directory). */
export const SINGLETON_KINDS: ReadonlySet<ResourceKind> = new Set(['stateVariables', 'variables', 'project']);

/** The one repo path of a singleton type: `<directory>/<fileName>`, or just `<fileName>` at the root. */
export function singletonPath(type: Pick<DefinitionType, 'directory' | 'fileName'>): string {
  return type.directory ? `${type.directory}/${type.fileName}` : type.fileName;
}

export function isSingletonType(type: Pick<DefinitionType, 'key'>): boolean {
  return SINGLETON_KINDS.has(type.key);
}

const GITLESS = /^([a-z_]+)\/(.+) \((ADDED|MODIFIED|DELETED|CONFLICT)\)$/;

/** `knowledge_base` → `knowledgeBase` etc., via the types' `snapshotType`. */
function gitlessKind(type: string, types: DefinitionType[]): ResourceKind {
  return types.find((t) => t.snapshotType.toLowerCase() === type)?.key ?? 'other';
}

const regexCache = new Map<string, RegExp | null>();
function compile(pattern: string): RegExp | null {
  if (!regexCache.has(pattern)) {
    try {
      regexCache.set(pattern, new RegExp(pattern));
    } catch {
      regexCache.set(pattern, null);
    }
  }
  return regexCache.get(pattern) ?? null;
}

/** The definition type a repo file belongs to: its `pathPattern`, else `<directory>/<slug>/<fileName>`. */
export function definitionTypeForPath(
  path: string,
  types: DefinitionType[] = STATIC_DEFINITION_TYPES
): DefinitionType | undefined {
  return types.find((t) => {
    const re = compile(t.pathPattern);
    if (re) return re.test(path);
    if (isSingletonType(t)) return path === singletonPath(t);
    const parts = path.split('/');
    return parts[0] === t.directory && parts.length === 3 && parts[2] === t.fileName;
  });
}

export function parseChangedResource(
  raw: string,
  types: DefinitionType[] = STATIC_DEFINITION_TYPES
): ChangedResource {
  const gitless = GITLESS.exec(raw);
  if (gitless) {
    const kind = gitlessKind(gitless[1], types);
    const type = types.find((t) => t.key === kind);
    const label = type && isSingletonType(type) ? type.label : undefined;
    return { key: raw, kind, slug: gitless[2], action: gitless[3] as ResourceAction, raw, ...(label ? { label } : {}) };
  }
  const type = definitionTypeForPath(raw, types);
  if (type && isSingletonType(type)) {
    return { key: singletonPath(type), kind: type.key, slug: type.key, action: null, raw, label: type.label };
  }
  const parts = raw.split('/');
  if (type && parts.length >= 2) {
    return { key: `${parts[0]}/${parts[1]}`, kind: type.key, slug: parts[1], action: null, raw };
  }
  return { key: raw, kind: 'other', slug: raw, action: null, raw };
}

/** `parseChangedResource` over a list, collapsing several files of one resource into one row. */
export function parseChangedResources(
  raws: readonly string[],
  types: DefinitionType[] = STATIC_DEFINITION_TYPES
): ChangedResource[] {
  const out: ChangedResource[] = [];
  const seen = new Set<string>();
  for (const raw of raws) {
    const resource = parseChangedResource(raw, types);
    if (seen.has(resource.key)) continue;
    seen.add(resource.key);
    out.push(resource);
  }
  return out;
}

const ENTITY_TYPE_OF_KIND: Partial<Record<ResourceKind, string>> = {
  agent: 'agent',
  tool: 'tool',
  knowledgeBase: 'knowledge_base',
  function: 'function',
  skill: 'skill',
  // Singletons: the gitless preview/conflict entity type is the definition type key itself.
  stateVariables: 'stateVariables',
  variables: 'variables',
  project: 'project'
};

/** The resource kind of a gitless entity type label (`knowledge_base`, `function`, …); `other` when unknown. */
export function kindOfEntityType(entityType: string): ResourceKind {
  if (entityType === 'knowledgeBase') return 'knowledgeBase';
  if (entityType === 'state_variables') return 'stateVariables';
  const hit = Object.entries(ENTITY_TYPE_OF_KIND).find(([, v]) => v === entityType);
  return (hit?.[0] as ResourceKind | undefined) ?? 'other';
}

/** The gitless preview's detail entry (`MergePreviewResult.entries`) for one changed resource, if any. */
export function findPreviewEntry<T extends { entityType: string; slug: string }>(
  entries: T[] | null | undefined,
  resource: Pick<ChangedResource, 'kind' | 'slug'>
): T | undefined {
  return entries?.find((e) => kindOfEntityType(e.entityType) === resource.kind && e.slug === resource.slug);
}

/** Whether a gitless conflict row (`details.entityType`/`slug`) is about this resource. */
export function isConflictFor(details: { entityType: string; slug: string }, resource: Pick<ChangedResource, 'kind' | 'slug'>): boolean {
  // Entity types arrive as the backend's snake_case label (`state_variables`, `knowledge_base`).
  return kindOfEntityType(details.entityType) === resource.kind && details.slug === resource.slug;
}

export const KIND_LABEL: Record<ResourceKind, string> = {
  agent: 'Agents',
  tool: 'Tools',
  knowledgeBase: 'Knowledge',
  function: 'Functions',
  skill: 'Skills',
  stateVariables: 'State variables',
  variables: 'Variables',
  project: 'Project settings',
  other: 'Other files'
};

/** Singular noun per kind, for "Adds 2 functions"-style impact lines. */
export const KIND_NOUN: Record<ResourceKind, string> = {
  agent: 'agent',
  tool: 'tool',
  knowledgeBase: 'knowledge base',
  function: 'function',
  skill: 'skill',
  stateVariables: 'state variable declaration',
  variables: 'variable schema',
  project: 'project setting',
  other: 'file'
};

export const KIND_ORDER: ResourceKind[] = [
  'agent',
  'tool',
  'knowledgeBase',
  'function',
  'skill',
  'variables',
  'stateVariables',
  'project',
  'other'
];

export const ACTION_BADGE: Record<ResourceAction, { letter: string; tone: 'success' | 'warning' | 'danger' | 'brand'; label: string }> = {
  ADDED: { letter: 'A', tone: 'success', label: 'added' },
  MODIFIED: { letter: 'M', tone: 'warning', label: 'changed' },
  DELETED: { letter: 'D', tone: 'danger', label: 'removed' },
  CONFLICT: { letter: 'C', tone: 'warning', label: 'conflict' }
};

/** Keys that differ between environments by construction (ids, shas, timestamps) — never a real change. */
const VOLATILE_KEY = /^(id|environmentId|projectId|filePath|createdAt|updatedAt|lastRefreshedAt|syncStatus|sourceCommitSha|sourceBlobSha|pendingPrUrl|parentAgentId|lastRun)$/;

/**
 * Stable, human-diffable JSON of a resource's definition with environment-specific noise removed,
 * for the client-composed source-vs-target diff (merge preview centre pane). Keys are sorted so the diff
 * reflects content, not serialisation order.
 */
export function definitionText(entity: unknown): string | null {
  if (entity == null) return null;
  const strip = (value: unknown): unknown => {
    if (Array.isArray(value)) return value.map(strip);
    if (value && typeof value === 'object') {
      return Object.fromEntries(
        Object.entries(value as Record<string, unknown>)
          .filter(([k]) => !VOLATILE_KEY.test(k))
          .toSorted(([a], [b]) => a.localeCompare(b))
          .map(([k, v]) => [k, strip(v)])
      );
    }
    return value;
  };
  return JSON.stringify(strip(entity), null, 2);
}
