'use client';

/** Helpers shared by the function editor's sections (issue grouping, toasts, badges). */
import { toast } from 'sonner';
import { Icons } from '@/components/icons';
import type { FunctionChangeResult } from '@/types/platform';
import { locateIssue, type FormIssue, type FunctionForm } from '../../lib/definition';

export type EditorTab = 'definition' | 'runs';

export type FormPatch = (p: Partial<FunctionForm>) => void;

export function slugify(name: string) {
  return name
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 63);
}

/** Toast for a change-proposal result: PR opened vs. committed/saved. */
export function announceChange(result: FunctionChangeResult | undefined, done: string) {
  if (result?.pendingPrUrl || result?.prNumber) {
    const url = result.pendingPrUrl;
    toast.success(
      result.prNumber ? `Pull request #${result.prNumber} opened` : 'Pull request opened',
      {
        action: url
          ? { label: 'Open', onClick: () => window.open(url, '_blank', 'noopener') }
          : undefined
      }
    );
  } else {
    toast.success(done);
  }
}

export interface GroupedIssues {
  basics: Record<string, string[]>;
  params: string[];
  triggers: string[];
  steps: Record<string, Record<string, string[]>>;
  stepsGeneral: string[];
  other: string[];
  total: number;
}

export function groupIssues(issues: FormIssue[], form: FunctionForm): GroupedIssues {
  const ids = form.steps.map((s) => s.id.trim());
  const g: GroupedIssues = {
    basics: {},
    params: [],
    triggers: [],
    steps: {},
    stepsGeneral: [],
    other: [],
    total: 0
  };
  const seen = new Set<string>();
  for (const issue of issues) {
    const k = `${issue.path}|${issue.message}`;
    if (seen.has(k)) continue;
    seen.add(k);
    g.total += 1;
    const loc = locateIssue(issue.path, ids);
    const push = (rec: Record<string, string[]>, key: string) =>
      (rec[key] = [...(rec[key] ?? []), issue.message]);
    if (loc.section === 'basics') push(g.basics, loc.field ?? '');
    else if (loc.section === 'params')
      g.params.push(loc.field ? `${loc.field}: ${issue.message}` : issue.message);
    else if (loc.section === 'triggers')
      g.triggers.push(loc.field ? `${loc.field}: ${issue.message}` : issue.message);
    else if (loc.section === 'steps' && loc.stepIndex !== undefined) {
      const stepUid = form.steps[loc.stepIndex].uid;
      g.steps[stepUid] = g.steps[stepUid] ?? {};
      push(g.steps[stepUid], loc.field ?? '');
    } else if (loc.section === 'steps')
      g.stepsGeneral.push(loc.field ? `${loc.field}: ${issue.message}` : issue.message);
    else g.other.push(`${issue.path ? `${issue.path}: ` : ''}${issue.message}`);
  }
  return g;
}

export function IssueList({ items }: { items: string[] }) {
  if (items.length === 0) return null;
  return (
    <ul className='text-danger-text flex flex-col gap-0.5 text-caption'>
      {items.map((m) => (
        <li key={m}>{m}</li>
      ))}
    </ul>
  );
}

export function ValidationBadge({
  validating,
  count,
  unavailable
}: {
  validating: boolean;
  count: number;
  unavailable: boolean;
}) {
  if (count > 0) {
    return (
      <span className='text-danger-text inline-flex items-center gap-1 text-meta'>
        <Icons.alertCircle size={15} />
        {count} {count === 1 ? 'issue' : 'issues'}
      </span>
    );
  }
  if (validating) {
    return (
      <span className='text-ink-4 inline-flex items-center gap-1 text-meta'>
        <Icons.spinner size={15} className='animate-spin' />
        Validating…
      </span>
    );
  }
  if (unavailable) {
    return (
      <span
        className='text-ink-4 inline-flex items-center gap-1 text-meta'
        title='POST …/functions/validate failed'
      >
        <Icons.info size={15} />
        Server validation unavailable
      </span>
    );
  }
  return (
    <span className='text-success-text inline-flex items-center gap-1 text-meta'>
      <Icons.circleCheck size={15} />
      Valid
    </span>
  );
}
