/**
 * Pure helpers behind the Environment tab's key × environment matrix
 * (`components/environment-variables-table.tsx`): row building, filtering, gap detection and the
 * "Used by" references. No React here — see `hooks/use-variable-matrix.ts` for the wiring.
 */
import type { Agent, Environment, Tool, ToolParamBinding } from '@/types/platform';
import { variableType, type EnvVar, type VariableType } from './variable-schema';

export type Reference = {
  kind: 'agent' | 'tool';
  id: string;
  name: string;
  where: string;
  snippet?: string;
};

export type Row = {
  key: string;
  /** This environment's row, if the key is set here. */
  current: EnvVar | undefined;
  /** Per environment id → that environment's variable (undefined = not set there). */
  byEnv: Map<string, EnvVar | undefined>;
  refs: Reference[];
};

export type Column = {
  env: Environment | undefined;
  id: string;
  isCurrent: boolean;
  loading: boolean;
};

export type TypeFilter = 'all' | VariableType | 'secret';

export const TYPE_FILTER_OPTIONS: { key: TypeFilter; label: string }[] = [
  { key: 'all', label: 'All types' },
  { key: 'string', label: 'string' },
  { key: 'number', label: 'number' },
  { key: 'boolean', label: 'boolean' },
  { key: 'json', label: 'json' },
  { key: 'secret', label: 'secret' }
];

export type Gap = { row: Row; env: Environment | undefined };

function escapeRegExp(s: string) {
  return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

export function findReferences(key: string, agents: Agent[], tools: Tool[]): Reference[] {
  const re = new RegExp(`\\bvars\\.${escapeRegExp(key)}\\b`);
  const refs: Reference[] = [];
  for (const agent of agents) {
    const lines = (agent.instructionsText ?? '').split('\n');
    const idx = lines.findIndex((l) => re.test(l));
    if (idx >= 0) {
      refs.push({
        kind: 'agent',
        id: agent.id,
        name: agent.name,
        where: `instructions, line ${idx + 1}`,
        snippet: lines[idx].trim()
      });
    }
  }
  for (const tool of tools) {
    if (re.test(JSON.stringify(tool.implementationBinding ?? {}))) {
      refs.push({ kind: 'tool', id: tool.id, name: tool.slug, where: 'request' });
    }
    const bindings = (tool.paramBindings ?? {}) as Record<string, ToolParamBinding>;
    for (const [param, binding] of Object.entries(bindings)) {
      if ((binding.source === 'GLOBAL' || binding.source === 'SECRET') && binding.varKey === key) {
        refs.push({
          kind: 'tool',
          id: `${tool.id}:${param}`,
          name: tool.slug,
          where: `parameter ${param}`
        });
      }
    }
  }
  return refs;
}

export function countRefs(refs: Reference[]) {
  return {
    agents: new Set(refs.filter((r) => r.kind === 'agent').map((r) => r.id)).size,
    tools: new Set(refs.filter((r) => r.kind === 'tool').map((r) => r.id.split(':')[0])).size
  };
}

/**
 * One row per key across the loaded environments. Keys keep the API's creation order: the current
 * environment's keys first, then keys only set elsewhere.
 */
export function buildRows(
  currentEnvId: string,
  perEnv: Map<string, EnvVar[]>,
  refsFor: (key: string) => Reference[]
): Row[] {
  const keys = new Set<string>();
  for (const list of perEnv.values()) for (const v of list) keys.add(v.key);
  return [...keys].map((key) => {
    const byEnv = new Map<string, EnvVar | undefined>();
    for (const [id, list] of perEnv)
      byEnv.set(
        id,
        list.find((v) => v.key === key)
      );
    return { key, current: byEnv.get(currentEnvId), byEnv, refs: refsFor(key) };
  });
}

/** The row's representative variable: this environment's, else the first environment that sets it. */
export function anyVariable(row: Row): EnvVar | undefined {
  return row.current ?? [...row.byEnv.values()].find(Boolean);
}

/** Type filter + search over key, description and plain (non-secret) values. */
export function filterRows(rows: Row[], search: string, typeFilter: TypeFilter): Row[] {
  const q = search.trim().toLowerCase();
  return rows.filter((r) => {
    const anyVar = anyVariable(r);
    if (typeFilter === 'secret' && !anyVar?.isSecret) return false;
    if (typeFilter !== 'all' && typeFilter !== 'secret' && variableType(anyVar) !== typeFilter)
      return false;
    if (!q) return true;
    return (
      r.key.toLowerCase().includes(q) ||
      (anyVar?.description ?? '').toLowerCase().includes(q) ||
      [...r.byEnv.values()].some(
        (v) => v && !v.isSecret && (v.value ?? '').toLowerCase().includes(q)
      )
    );
  });
}

/**
 * A gap = set on this environment but not set on another one (keys set elsewhere but not here are
 * flagged in the current column instead). Referenced keys first — those are the ones that break a tool.
 */
export function findGaps(rows: Row[], columns: Column[]): Gap[] {
  return rows
    .filter((r) => r.current)
    .flatMap((r) =>
      columns
        .filter((c) => !c.isCurrent && !c.loading && !r.byEnv.get(c.id))
        .map((c) => ({ row: r, env: c.env }))
    )
    .toSorted((a, b) => b.row.refs.length - a.row.refs.length);
}
