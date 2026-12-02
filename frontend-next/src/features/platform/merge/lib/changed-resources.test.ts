import { describe, expect, test } from 'bun:test';
import type { DefinitionType } from '@/features/platform/definition-types/api/service';
import {
  definitionTypeForPath,
  findPreviewEntry,
  isConflictFor,
  kindOfEntityType,
  parseChangedResource,
  parseChangedResources,
  STATIC_DEFINITION_TYPES
} from './changed-resources';

describe('definition-type path matching (static fallback)', () => {
  test.each([
    ['agents/support/agent.yaml', 'agent'],
    ['tools/lookup-order/tool.yaml', 'tool'],
    ['knowledge/faq/kb.yaml', 'knowledgeBase'],
    ['functions/classify-outcome/function.yaml', 'function'],
    ['skills/refund-policy/SKILL.md', 'skill'],
    ['skills/refund-policy/references/edge-cases.md', 'skill'],
    ['state/variables.yaml', 'stateVariables'],
    ['variables.yaml', 'variables'],
    ['project.yaml', 'project']
  ])('%s → %s', (path, key) => {
    expect(definitionTypeForPath(path)?.key).toBe(key as never);
  });

  test.each([
    'README.md',
    'skills/refund-policy/notes.txt',
    'skills/refund-policy/references/nested/deep.md',
    'agents/support/prompt.md',
    'functions/x/function.json',
    'state/other.yaml',
    'nested/variables.yaml',
    'agents/support/project.yaml'
  ])('%s → no type', (path) => {
    expect(definitionTypeForPath(path)).toBeUndefined();
  });
});

describe('parseChangedResources', () => {
  test('a skill and its references collapse into one skills/<slug> row', () => {
    const rows = parseChangedResources([
      'skills/refund-policy/SKILL.md',
      'skills/refund-policy/references/edge-cases.md',
      'skills/other/references/a.md',
      'functions/classify/function.yaml',
      'README.md'
    ]);
    expect(rows.map((r) => [r.key, r.kind, r.slug])).toEqual([
      ['skills/refund-policy', 'skill', 'refund-policy'],
      ['skills/other', 'skill', 'other'],
      ['functions/classify', 'function', 'classify'],
      ['README.md', 'other', 'README.md']
    ]);
    expect(rows[0].action).toBeNull();
  });

  test('singleton files are one row each, slug = type key, label from the type', () => {
    const rows = parseChangedResources([
      'variables.yaml',
      'state/variables.yaml',
      'project.yaml',
      'variables.yaml',
      'agents/support/agent.yaml'
    ]);
    expect(rows.map((r) => [r.key, r.kind, r.slug, r.label])).toEqual([
      ['variables.yaml', 'variables', 'variables', 'Variables'],
      ['state/variables.yaml', 'stateVariables', 'stateVariables', 'State variables'],
      ['project.yaml', 'project', 'project', 'Project settings'],
      ['agents/support', 'agent', 'support', undefined]
    ]);
  });

  test('gitless singleton labels', () => {
    expect(parseChangedResource('state_variables/stateVariables (MODIFIED)')).toMatchObject({
      kind: 'stateVariables',
      slug: 'stateVariables',
      action: 'MODIFIED',
      label: 'State variables'
    });
    expect(parseChangedResource('variables/variables (ADDED)')).toMatchObject({ kind: 'variables', label: 'Variables' });
    expect(parseChangedResource('project/project (CONFLICT)')).toMatchObject({ kind: 'project', action: 'CONFLICT' });
    expect(parseChangedResource('agent/support (ADDED)').label).toBeUndefined();
  });

  test('singleton fallback without a usable pattern matches the exact path only', () => {
    const broken: DefinitionType[] = STATIC_DEFINITION_TYPES.filter((t) => ['variables', 'stateVariables'].includes(t.key)).map(
      (t) => ({ ...t, pathPattern: '([' })
    );
    expect(parseChangedResource('variables.yaml', broken).kind).toBe('variables');
    expect(parseChangedResource('state/variables.yaml', broken).kind).toBe('stateVariables');
    expect(parseChangedResource('state/x/variables.yaml', broken).kind).toBe('other');
  });

  test('gitless labels for every type', () => {
    expect(parseChangedResource('function/classify (ADDED)')).toMatchObject({
      kind: 'function',
      slug: 'classify',
      action: 'ADDED'
    });
    expect(parseChangedResource('skill/refund-policy (CONFLICT)')).toMatchObject({
      kind: 'skill',
      action: 'CONFLICT'
    });
    expect(parseChangedResource('knowledge_base/faq (MODIFIED)').kind).toBe('knowledgeBase');
    expect(parseChangedResource('widget/x (MODIFIED)').kind).toBe('other');
  });

  test('driven by the served registry, not the static list', () => {
    const served: DefinitionType[] = [
      ...STATIC_DEFINITION_TYPES.filter((t) => t.key !== 'skill'),
      {
        key: 'skill',
        snapshotType: 'SKILL',
        directory: 'playbook-skills',
        fileName: 'SKILL.md',
        label: 'Skill',
        pluralLabel: 'Skills',
        pathPattern: '^playbook-skills/[^/]+/SKILL\\.md$'
      }
    ];
    expect(parseChangedResource('playbook-skills/a/SKILL.md', served).kind).toBe('skill');
    expect(parseChangedResource('skills/a/SKILL.md', served).kind).toBe('other');
  });

  test('an invalid pattern falls back to directory/slug/fileName', () => {
    const broken: DefinitionType[] = [{ ...STATIC_DEFINITION_TYPES[3], pathPattern: '([' }];
    expect(parseChangedResource('functions/a/function.yaml', broken).kind).toBe('function');
  });
});

describe('gitless entity types', () => {
  test('kindOfEntityType', () => {
    expect(kindOfEntityType('knowledge_base')).toBe('knowledgeBase');
    expect(kindOfEntityType('knowledgeBase')).toBe('knowledgeBase');
    expect(kindOfEntityType('function')).toBe('function');
    expect(kindOfEntityType('skill')).toBe('skill');
    expect(kindOfEntityType('stateVariables')).toBe('stateVariables');
    expect(kindOfEntityType('variables')).toBe('variables');
    expect(kindOfEntityType('project')).toBe('project');
    expect(kindOfEntityType('nope')).toBe('other');
  });

  test('preview entries and conflicts match functions and skills', () => {
    const entries = [
      { entityType: 'function', slug: 'a' },
      { entityType: 'skill', slug: 'a' }
    ];
    expect(findPreviewEntry(entries, { kind: 'skill', slug: 'a' })).toBe(entries[1]);
    expect(
      isConflictFor({ entityType: 'function', slug: 'a' }, { kind: 'function', slug: 'a' })
    ).toBe(true);
    expect(isConflictFor({ entityType: 'function', slug: 'a' }, { kind: 'skill', slug: 'a' })).toBe(
      false
    );
  });

  test('preview entries match the backend snake_case labels of environment-level files and knowledge bases', () => {
    // BranchPreviewDiff / the gitless engine label entries with the lower-cased snapshot type.
    const entries = [
      { entityType: 'state_variables', slug: 'stateVariables' },
      { entityType: 'variables', slug: 'variables' },
      { entityType: 'project', slug: 'project' },
      { entityType: 'knowledge_base', slug: 'faq' }
    ];
    expect(findPreviewEntry(entries, { kind: 'stateVariables', slug: 'stateVariables' })).toBe(entries[0]);
    expect(findPreviewEntry(entries, { kind: 'variables', slug: 'variables' })).toBe(entries[1]);
    expect(findPreviewEntry(entries, { kind: 'project', slug: 'project' })).toBe(entries[2]);
    expect(findPreviewEntry(entries, { kind: 'knowledgeBase', slug: 'faq' })).toBe(entries[3]);
    expect(isConflictFor(entries[0], { kind: 'stateVariables', slug: 'stateVariables' })).toBe(true);
  });
});

describe('definition-type path matching with the server registry', () => {
  // Exactly what `GET /api/v1/definition-types` serves (per-character escaping, valid in JS).
  const served: DefinitionType[] = STATIC_DEFINITION_TYPES.map((t) => ({
    ...t,
    pathPattern:
      t.key === 'skill'
        ? '^skills/[^/]+/(SKILL\\.md|references/[^/]+\\.md)$'
        : t.key === 'stateVariables'
          ? '^state/variables\\.yaml$'
          : t.key === 'variables'
            ? '^variables\\.yaml$'
            : t.key === 'project'
              ? '^project\\.yaml$'
              : `^${t.directory}/[^/]+/${t.fileName.replaceAll('.', '\\.')}$`
  }));

  test('singleton files from the served registry', () => {
    expect(
      parseChangedResources(['state/variables.yaml', 'variables.yaml', 'project.yaml'], served).map((r) => `${r.kind}:${r.slug}`)
    ).toEqual(['stateVariables:stateVariables', 'variables:variables', 'project:project']);
  });

  test('function and skill files group under their kinds', () => {
    expect(
      parseChangedResources(['functions/welcome/function.yaml', 'skills/short-answers/SKILL.md'], served).map(
        (r) => `${r.kind}:${r.slug}`
      )
    ).toEqual(['function:welcome', 'skill:short-answers']);
    expect(definitionTypeForPath('knowledge/faq/kb.yaml', served)?.key).toBe('knowledgeBase');
  });
});
