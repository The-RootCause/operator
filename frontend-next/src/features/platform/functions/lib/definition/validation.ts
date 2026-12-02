// Client-side structural checks (the server's validate endpoint is authoritative) and issue-path location.
import { SLUG_RE, STEP_ID_RE } from './constants';
import type { FunctionForm } from './form';
import { parseJsonText } from './internal';
import { stepTargets } from './targets';
import { coerceParamDefault } from './values';

export interface FormIssue {
  path: string;
  message: string;
}

/** Structural checks the editor can do instantly; the server's validate endpoint is authoritative. */
export function validateForm(form: FunctionForm): FormIssue[] {
  const issues: FormIssue[] = [];
  if (!form.slug.trim()) issues.push({ path: 'slug', message: 'Slug is required' });
  else if (!SLUG_RE.test(form.slug.trim()))
    issues.push({
      path: 'slug',
      message: 'Lowercase letters, digits and dashes; must start with a letter or digit'
    });

  const paramNames = new Set<string>();
  form.params.forEach((p, i) => {
    const n = p.name.trim();
    if (!n) issues.push({ path: `params[${i}].name`, message: 'Name is required' });
    else if (paramNames.has(n))
      issues.push({ path: `params[${i}].name`, message: `Duplicate param "${n}"` });
    paramNames.add(n);
    if (p.defaultText.trim() && p.type !== 'string') {
      const d = coerceParamDefault(p.type, p.defaultText);
      const ok =
        (p.type === 'number' && typeof d === 'number') ||
        (p.type === 'integer' && typeof d === 'number' && Number.isInteger(d)) ||
        (p.type === 'boolean' && typeof d === 'boolean') ||
        (p.type === 'object' && !!d && typeof d === 'object' && !Array.isArray(d)) ||
        (p.type === 'array' && Array.isArray(d));
      if (!ok)
        issues.push({ path: `params[${i}].default`, message: `Default is not a valid ${p.type}` });
    }
  });

  if (form.steps.length === 0) issues.push({ path: 'steps', message: 'Add at least one step' });
  const ids = new Set<string>();
  form.steps.forEach((s, i) => {
    const id = s.id.trim();
    if (!id) issues.push({ path: `steps[${i}].id`, message: 'Step id is required' });
    else if (!STEP_ID_RE.test(id))
      issues.push({
        path: `steps[${i}].id`,
        message: 'Letters, digits, _ and -; start with a letter'
      });
    else if (ids.has(id))
      issues.push({ path: `steps[${i}].id`, message: `Duplicate step id "${id}"` });
    ids.add(id);
  });
  form.steps.forEach((s, i) => {
    for (const t of stepTargets(s)) {
      if (!ids.has(t.target))
        issues.push({ path: `steps[${i}].${t.field}`, message: `Unknown step "${t.target}"` });
      else if (t.target === s.id.trim())
        issues.push({ path: `steps[${i}].${t.field}`, message: 'A step cannot point to itself' });
    }
    const need = (cond: boolean, field: string, message: string) =>
      cond && issues.push({ path: `steps[${i}].${field}`, message });
    switch (s.type) {
      case 'llm':
        need(!s.modelConfig.trim(), 'modelConfig', 'Pick a model config');
        need(!s.prompt.trim(), 'prompt', 'Prompt is required');
        if (s.structured) {
          const parsed = parseJsonText(s.schemaText);
          if (!parsed.ok)
            issues.push({ path: `steps[${i}].output.schema`, message: 'Schema is not valid JSON' });
          else if (
            !parsed.value ||
            typeof parsed.value !== 'object' ||
            (parsed.value as { type?: unknown }).type !== 'object'
          )
            issues.push({
              path: `steps[${i}].output.schema`,
              message: 'Schema root must be { "type": "object" }'
            });
        }
        if (s.retries !== null && (s.retries < 0 || s.retries > 3))
          issues.push({ path: `steps[${i}].output.retries`, message: 'Retries must be 0–3' });
        break;
      case 'if':
        need(!s.when.trim(), 'when', 'Condition is required');
        need(!s.thenTarget.trim(), 'then', 'Pick the step to run when true');
        break;
      case 'switch':
        need(s.cases.length === 0, 'cases', 'Add at least one case');
        s.cases.forEach((c, ci) => {
          if (!c.when.trim())
            issues.push({
              path: `steps[${i}].cases[${ci}].when`,
              message: 'Condition is required'
            });
          if (!c.next.trim())
            issues.push({ path: `steps[${i}].cases[${ci}].next`, message: 'Pick a target step' });
        });
        break;
      case 'transform':
        need(!s.expression.trim(), 'expression', 'Expression is required');
        break;
      case 'call_tool':
        need(!s.tool.trim(), 'tool', 'Pick a tool');
        break;
      case 'webhook':
        need(!s.url.trim(), 'url', 'URL is required');
        break;
    }
  });
  if (form.startStepId.trim() && !ids.has(form.startStepId.trim()))
    issues.push({ path: 'startStepId', message: `Unknown step "${form.startStepId.trim()}"` });
  form.triggers.forEach((t, i) => {
    if (form.triggers.findIndex((x) => x.on === t.on) !== i)
      issues.push({ path: `triggers[${i}].on`, message: 'Trigger listed twice' });
  });
  return issues;
}

/**
 * Where an issue path belongs in the editor. Accepts `steps[2].next`, `steps.2.next`,
 * `/steps/2/next` and `steps.<stepId>.next` (server path formats aren't pinned in the contract).
 */
export function locateIssue(
  path: string,
  stepIds: string[]
): {
  section: 'basics' | 'params' | 'triggers' | 'steps' | 'other';
  stepIndex?: number;
  field?: string;
} {
  const p = path
    .replace(/^\$\.?/, '')
    .replace(/^\//, '')
    .replace(/\//g, '.')
    .replace(/\[(\d+)\]/g, '.$1');
  const parts = p.split('.').filter(Boolean);
  const head = parts[0] ?? '';
  if (head === 'steps') {
    const key = parts[1];
    if (key === undefined) return { section: 'steps' };
    let index = /^\d+$/.test(key) ? Number(key) : stepIds.indexOf(key);
    if (index < 0 || index >= stepIds.length) index = -1;
    const field = parts.slice(2).join('.') || undefined;
    return index >= 0 ? { section: 'steps', stepIndex: index, field } : { section: 'steps', field };
  }
  if (head === 'params') return { section: 'params', field: parts.slice(1).join('.') || undefined };
  if (head === 'triggers')
    return { section: 'triggers', field: parts.slice(1).join('.') || undefined };
  if (['slug', 'name', 'description', 'startStepId'].includes(head))
    return { section: 'basics', field: head };
  return { section: 'other' };
}
