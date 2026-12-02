import { describe, expect, test } from 'bun:test';
import {
  emptySkillForm,
  formToRequest,
  groupSkillIssues,
  importSkill,
  locateSkillIssue,
  normalizeAllowedTools,
  patchSkillForm,
  referenceNameError,
  requestHash,
  skillToForm,
  slugify,
  validateSkillForm
} from './skill-form';

const parsed = {
  slug: 'refund-policy',
  name: 'Refund policy',
  description: 'Use when a customer asks for a refund.',
  body: '# Refunds\n\nCheck the order first.',
  allowedTools: ['lookup-order', 'issue-refund'],
  references: [{ name: 'edge-cases.md', content: 'Partial refunds…' }],
  frontmatter: { license: 'MIT' }
};

describe('normalizeAllowedTools', () => {
  test('space- or comma-separated strings and lists', () => {
    expect(normalizeAllowedTools('a b,c ,, d')).toEqual(['a', 'b', 'c', 'd']);
    expect(normalizeAllowedTools(['a', ' a ', 'b', ''])).toEqual(['a', 'b']);
    expect(normalizeAllowedTools(null)).toEqual([]);
  });
});

describe('skillToForm / importSkill keep every field (§7e)', () => {
  test('the description survives whatever order the keys arrive in', () => {
    const orders = [
      parsed,
      { description: parsed.description, name: parsed.name, slug: parsed.slug, body: parsed.body },
      { body: parsed.body, description: parsed.description, name: parsed.name }
    ];
    for (const skill of orders) {
      const form = skillToForm(skill);
      expect(form.description).toBe(parsed.description);
      expect(form.name).toBe(parsed.name);
      expect(form.slug).toBe('refund-policy');
    }
  });

  test('import replaces all fields at once, keeping a fixed slug', () => {
    const current = { ...emptySkillForm(), slug: 'existing', description: 'old' };
    const next = importSkill(current, { ...parsed, slug: 'other' }, { keepSlug: true });
    expect(next.slug).toBe('existing');
    expect(next.description).toBe(parsed.description);
    expect(next.allowedTools).toEqual(['lookup-order', 'issue-refund']);
    expect(next.references.map((r) => r.name)).toEqual(['edge-cases.md']);
    expect(next.frontmatter).toEqual({ license: 'MIT' });
  });

  test('on create the slug comes from the import, derived from the name when missing', () => {
    const next = importSkill(
      emptySkillForm(),
      { name: 'Order Lookup!', description: 'd', body: '' },
      { keepSlug: false }
    );
    expect(next.slug).toBe('order-lookup');
    expect(next.description).toBe('d');
  });

  test('sequential patches on the latest form never drop earlier ones', () => {
    let form = emptySkillForm();
    form = patchSkillForm(form, { description: 'keep me' });
    form = patchSkillForm(form, { name: 'Name', slug: slugify('Name') });
    expect(form).toMatchObject({ description: 'keep me', name: 'Name', slug: 'name' });
  });
});

describe('formToRequest', () => {
  test('round-trips a loaded skill and is order-independent for dirty checks', () => {
    const request = formToRequest(skillToForm(parsed));
    expect(request).toEqual(parsed);
    const reordered = { frontmatter: parsed.frontmatter, ...request };
    expect(requestHash(reordered)).toBe(requestHash(request));
  });

  test('drops blank references and empty optional parts', () => {
    const form = { ...skillToForm({ slug: 's', name: ' n ', description: ' d ', body: 'b' }) };
    form.references = [{ uid: 'x', name: ' ', content: '' }];
    expect(formToRequest(form)).toEqual({ slug: 's', name: 'n', description: 'd', body: 'b' });
  });
});

describe('validation', () => {
  test('reference names', () => {
    expect(referenceNameError('notes.md', [])).toBeNull();
    expect(referenceNameError('notes.txt', [])).toBe('Must end with .md');
    expect(referenceNameError('a/b.md', [])).toBe('A file name only — no folders');
    expect(referenceNameError('notes.md', ['notes.md'])).toContain('Duplicate');
    expect(referenceNameError('', [])).toBe('Name the reference file');
  });

  test('form checks by backend path', () => {
    const form = { ...emptySkillForm(), slug: 'Bad Slug' };
    form.references = [
      { uid: '1', name: 'a.md', content: 'x' },
      { uid: '2', name: 'a.md', content: 'y' }
    ];
    const paths = validateSkillForm(form, { isCreate: true }).map((i) => i.path);
    expect(paths).toEqual(['slug', 'name', 'description', 'references[1].name']);
    expect(validateSkillForm(form, { isCreate: false }).map((i) => i.path)).not.toContain('slug');
  });

  test('issue paths land on their field', () => {
    expect(locateSkillIssue('allowed-tools')).toEqual({ field: 'allowedTools' });
    expect(locateSkillIssue('references[2].name')).toEqual({ field: 'references', index: 2 });
    expect(locateSkillIssue('references.1.content')).toEqual({ field: 'references', index: 1 });
    expect(locateSkillIssue('frontmatter.name')).toEqual({ field: 'name' });
    expect(locateSkillIssue('')).toEqual({ field: 'other' });
    const g = groupSkillIssues([
      { path: 'description', message: 'Required' },
      { path: 'description', message: 'Required' },
      { path: 'references[0].name', message: 'Bad' },
      { path: '', message: 'Missing frontmatter' }
    ]);
    expect(g.total).toBe(3);
    expect(g.fields.description).toEqual(['Required']);
    expect(g.references[0]).toEqual(['Bad']);
    expect(g.other).toEqual(['Missing frontmatter']);
  });
});
