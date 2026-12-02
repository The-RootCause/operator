// Skill editor form state: SkillDetail / SkillWriteRequest ⇄ form, client-side checks and issue
// location. Pure (unit-tested in `skill-form.test.ts`).
//
// The form is ONE object, always replaced or patched as a whole (`skillToForm`, `importSkill`,
// `patchSkillForm`) — never field by field from a loop over another object's keys, so a later
// field can't overwrite an earlier one and the description can't get lost depending on key order
// (§7e: an import that set name, then slug-from-name, then description raced and dropped it).

import type { SkillIssue, SkillReference, SkillWriteRequest } from '../api/service';

export interface ReferenceForm {
  /** Stable React key; not sent. */
  uid: string;
  name: string;
  content: string;
}

export interface SkillForm {
  slug: string;
  name: string;
  description: string;
  allowedTools: string[];
  body: string;
  references: ReferenceForm[];
  /** Extra frontmatter keys — shown read-only, sent back unchanged. */
  frontmatter: Record<string, unknown>;
}

export const SLUG_RE = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;
export const DESCRIPTION_MAX = 1024;

let uidCounter = 0;
export function refUid(): string {
  uidCounter += 1;
  return `ref-${uidCounter}`;
}

export function emptySkillForm(): SkillForm {
  return {
    slug: '',
    name: '',
    description: '',
    allowedTools: [],
    body: '',
    references: [],
    frontmatter: {}
  };
}

export function slugify(name: string): string {
  return name
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 64)
    .replace(/-+$/, '');
}

/**
 * `allowed-tools` as a list: accepts a list, or a space- / comma-separated string (the SKILL.md
 * frontmatter allows both). Trimmed, de-duplicated, order kept.
 */
export function normalizeAllowedTools(
  input: string | readonly string[] | null | undefined
): string[] {
  const parts = typeof input === 'string' ? input.split(/[\s,]+/) : [...(input ?? [])];
  const out: string[] = [];
  for (const p of parts) {
    const t = String(p).trim();
    if (t && !out.includes(t)) out.push(t);
  }
  return out;
}

function referencesToForm(refs: readonly SkillReference[] | null | undefined): ReferenceForm[] {
  return (refs ?? []).map((r) => ({ uid: refUid(), name: r.name ?? '', content: r.content ?? '' }));
}

/** The whole form from one skill object (a loaded detail or a parsed write request). */
export function skillToForm(skill: Partial<SkillWriteRequest> | null | undefined): SkillForm {
  if (!skill) return emptySkillForm();
  const name = skill.name ?? '';
  return {
    slug: skill.slug || (name ? slugify(name) : ''),
    name,
    description: skill.description ?? '',
    allowedTools: normalizeAllowedTools(skill.allowedTools),
    body: skill.body ?? '',
    references: referencesToForm(skill.references),
    frontmatter: { ...skill.frontmatter }
  };
}

/**
 * The form after importing a parsed SKILL.md (`POST …/skills/validate`'s `skill`): every field from
 * the import in one step. The slug is kept when it's fixed (editing an existing skill), otherwise
 * taken from the import (derived from its name when it has none).
 */
export function importSkill(
  current: SkillForm,
  imported: Partial<SkillWriteRequest>,
  opts: { keepSlug: boolean }
): SkillForm {
  const next = skillToForm(imported);
  if (opts.keepSlug || !next.slug) next.slug = current.slug;
  return next;
}

/** A partial update applied to the latest form (use with a functional `setState`). */
export function patchSkillForm(form: SkillForm, patch: Partial<SkillForm>): SkillForm {
  return { ...form, ...patch };
}

/** The request body for the form. Blank references are dropped; empty optional parts omitted. */
export function formToRequest(form: SkillForm): SkillWriteRequest {
  const request: SkillWriteRequest = {
    slug: form.slug.trim(),
    name: form.name.trim(),
    description: form.description.trim(),
    body: form.body
  };
  const tools = normalizeAllowedTools(form.allowedTools);
  if (tools.length > 0) request.allowedTools = tools;
  const references = form.references
    .filter((r) => r.name.trim() || r.content.trim())
    .map((r) => ({ name: r.name.trim(), content: r.content }));
  if (references.length > 0) request.references = references;
  if (Object.keys(form.frontmatter).length > 0) request.frontmatter = form.frontmatter;
  return request;
}

/** Key-order-independent fingerprint of a request, for dirty checks. */
export function requestHash(request: SkillWriteRequest): string {
  const stable = (v: unknown): unknown => {
    if (Array.isArray(v)) return v.map(stable);
    if (v && typeof v === 'object') {
      return Object.fromEntries(
        Object.keys(v as Record<string, unknown>)
          .toSorted()
          .map((k) => [k, stable((v as Record<string, unknown>)[k])])
      );
    }
    return v;
  };
  return JSON.stringify(stable(request));
}

/** Why a reference name is invalid (must be a plain `*.md` file name, unique), or null. */
export function referenceNameError(name: string, others: readonly string[]): string | null {
  const n = name.trim();
  if (!n) return 'Name the reference file';
  if (n.includes('/') || n.includes('\\')) return 'A file name only — no folders';
  if (!/\.md$/i.test(n) || n.length <= 3) return 'Must end with .md';
  if (others.some((o) => o.trim() === n)) return `Duplicate reference '${n}'`;
  return null;
}

/** Client-side checks, by the backend's issue paths (`slug`, `name`, `references[0].name`, …). */
export function validateSkillForm(form: SkillForm, opts: { isCreate: boolean }): SkillIssue[] {
  const issues: SkillIssue[] = [];
  const slug = form.slug.trim();
  if (opts.isCreate) {
    if (!slug) issues.push({ path: 'slug', message: 'Give the skill a slug' });
    else if (!SLUG_RE.test(slug) || slug.length > 64)
      issues.push({
        path: 'slug',
        message: 'Lowercase letters, digits and single dashes (at most 64)'
      });
  }
  if (!form.name.trim()) issues.push({ path: 'name', message: 'Give the skill a name' });
  if (!form.description.trim())
    issues.push({ path: 'description', message: 'Say when the model should use this skill' });
  else if (form.description.trim().length > DESCRIPTION_MAX)
    issues.push({ path: 'description', message: `At most ${DESCRIPTION_MAX} characters` });
  form.references.forEach((r, i) => {
    if (!r.name.trim() && !r.content.trim()) return;
    const others = form.references.filter((_, j) => j < i).map((x) => x.name);
    const error = referenceNameError(r.name, others);
    if (error) issues.push({ path: `references[${i}].name`, message: error });
  });
  return issues;
}

export type SkillField =
  | 'slug'
  | 'name'
  | 'description'
  | 'allowedTools'
  | 'body'
  | 'references'
  | 'other';

/** Where an issue path lands in the form; `index` for a reference row. */
export function locateSkillIssue(path: string | null | undefined): {
  field: SkillField;
  index?: number;
} {
  const p = (path ?? '').trim();
  const ref = /^references?(?:\[(\d+)\]|\.(\d+))?/.exec(p);
  if (ref) {
    const idx = ref[1] ?? ref[2];
    return idx !== undefined
      ? { field: 'references', index: Number(idx) }
      : { field: 'references' };
  }
  const head = p.replace(/^(skill|frontmatter)\./, '').split(/[.[]/)[0];
  switch (head) {
    case 'slug':
      return { field: 'slug' };
    case 'name':
      return { field: 'name' };
    case 'description':
      return { field: 'description' };
    case 'allowedTools':
    case 'allowed-tools':
    case 'allowed_tools':
      return { field: 'allowedTools' };
    case 'body':
    case 'content':
      return { field: 'body' };
    default:
      return { field: 'other' };
  }
}

export interface GroupedSkillIssues {
  fields: Partial<Record<Exclude<SkillField, 'references' | 'other'>, string[]>>;
  references: Record<number, string[]>;
  referencesGeneral: string[];
  other: string[];
  total: number;
}

export function groupSkillIssues(issues: readonly SkillIssue[]): GroupedSkillIssues {
  const g: GroupedSkillIssues = {
    fields: {},
    references: {},
    referencesGeneral: [],
    other: [],
    total: 0
  };
  const seen = new Set<string>();
  for (const issue of issues) {
    const key = `${issue.path}|${issue.message}`;
    if (seen.has(key)) continue;
    seen.add(key);
    g.total += 1;
    const loc = locateSkillIssue(issue.path);
    if (loc.field === 'references') {
      if (loc.index === undefined) g.referencesGeneral.push(issue.message);
      else g.references[loc.index] = [...(g.references[loc.index] ?? []), issue.message];
    } else if (loc.field === 'other') {
      g.other.push(issue.path ? `${issue.path}: ${issue.message}` : issue.message);
    } else {
      g.fields[loc.field] = [...(g.fields[loc.field] ?? []), issue.message];
    }
  }
  return g;
}

/** A frontmatter value as shown read-only: strings as-is, everything else as compact JSON. */
export function frontmatterValueText(value: unknown): string {
  if (typeof value === 'string') return value;
  if (value === null || value === undefined) return '';
  return JSON.stringify(value);
}
