/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import {
  EMPTY_RUNTIME_FORM,
  directToolOptions,
  formToRuntime,
  librarySkillSlugs,
  routingFieldError,
  runtimeEquals,
  runtimeToForm,
  skillErrors,
  validateRuntimeForm,
  withLibrarySlugs,
  type RuntimeFormState
} from './runtime-options';

const switchRuntime = {
  inheritGuardrails: false,
  directTool: {
    tool: 'request_human_handoff',
    arguments: { reason: '{{input.reason}}', priority: 2 },
    message: { select: '{{state.language}}', cases: { de: 'Gleich.', fr: 'Bientot.' }, default: 'Shortly.' }
  }
};

describe('runtime options form', () => {
  test('no runtime → defaults, and defaults → null (no runtime block)', () => {
    const form = runtimeToForm(null);
    expect(form).toEqual(EMPTY_RUNTIME_FORM);
    expect(formToRuntime(form)).toBeNull();
  });

  test('round trip keeps every value, including non-string arguments and the switch', () => {
    const form = runtimeToForm(switchRuntime);
    expect(form.inheritSharedInstructions).toBe(true);
    expect(form.inheritGuardrails).toBe(false);
    expect(form.messageMode).toBe('switch');
    expect(form.args).toEqual([
      { name: 'reason', value: '{{input.reason}}' },
      { name: 'priority', value: '2', json: true }
    ]);
    expect(runtimeEquals(formToRuntime(form), switchRuntime)).toBe(true);
  });

  test('unknown keys of the existing runtime are preserved', () => {
    const existing = { retrieval: { minRelevance: 0.4 }, inheritSharedInstructions: false };
    const form: RuntimeFormState = { ...runtimeToForm(existing), inheritSharedInstructions: true };
    expect(formToRuntime(form, existing)).toEqual({ retrieval: { minRelevance: 0.4 } });
  });

  test('a plain text message and blank argument rows', () => {
    const form: RuntimeFormState = {
      ...EMPTY_RUNTIME_FORM,
      directToolEnabled: true,
      tool: ' lookup ',
      args: [
        { name: 'q', value: '{{input.message}}' },
        { name: ' ', value: '' }
      ],
      messageText: 'Done.'
    };
    expect(formToRuntime(form)).toEqual({
      directTool: { tool: 'lookup', arguments: { q: '{{input.message}}' }, message: 'Done.' }
    });
    expect(validateRuntimeForm(form)).toEqual({});
  });

  test('validation mirrors the backend paths', () => {
    const base: RuntimeFormState = { ...EMPTY_RUNTIME_FORM, directToolEnabled: true };
    expect(validateRuntimeForm(base)).toEqual({
      'directTool.tool': 'Pick the tool to call',
      'directTool.message': 'Write the reply sent after the tool call'
    });
    expect(validateRuntimeForm({ ...base, tool: 'has space', messageText: 'x' })['directTool.tool']).toContain('Letters');
    const sw: RuntimeFormState = {
      ...base,
      tool: 't',
      messageMode: 'switch',
      cases: [
        { value: 'de', text: '' },
        { value: 'de', text: 'x' }
      ]
    };
    const errors = validateRuntimeForm(sw);
    expect(errors['directTool.message.select']).toBeDefined();
    expect(errors['directTool.message.default']).toBeDefined();
    expect(errors['directTool.message.cases.0']).toBe('Write the reply for this case');
    expect(errors['directTool.message.cases.1']).toBe("Duplicate case 'de'");
    expect(validateRuntimeForm({ ...EMPTY_RUNTIME_FORM, tool: '' })).toEqual({});
  });

  test('api field errors map onto the card', () => {
    expect(
      routingFieldError({ field: 'runtime.directTool.tool', message: 'runtime.directTool.tool: is required' })
    ).toEqual({ target: 'runtime', path: 'directTool.tool', message: 'is required' });
    expect(routingFieldError({ field: 'runtime', message: 'runtime must be an object' })?.path).toBe('');
    expect(routingFieldError({ field: 'guardrailsText', message: 'bad' })?.target).toBe('guardrailsText');
    expect(routingFieldError({ field: 'name', message: 'x' })).toBeNull();
    expect(routingFieldError(new Error('boom'))).toBeNull();
  });

  test('tool options always include the handoff built-in and the current value', () => {
    expect(directToolOptions(['lookup', 'book'], 'legacy')).toEqual([
      'book',
      'legacy',
      'lookup',
      'request_human_handoff'
    ]);
  });

  test('runtimeEquals ignores key order and treats {} as null', () => {
    expect(runtimeEquals({ a: 1, b: { c: 2, d: 3 } }, { b: { d: 3, c: 2 }, a: 1 })).toBe(true);
    expect(runtimeEquals({}, null)).toBe(true);
    expect(runtimeEquals({ inheritGuardrails: false }, null)).toBe(false);
  });
});

describe('runtime.skills', () => {
  const inline = { name: 'tone', description: 'Use for replies', content: 'Be brief.' };

  test('plain list round-trips, library and inline items in order', () => {
    const runtime = { skills: ['refund-policy', inline] };
    const form = runtimeToForm(runtime);
    expect(form.skills).toEqual([
      { kind: 'library', slug: 'refund-policy' },
      { kind: 'inline', ...inline }
    ]);
    expect(form.scopeTools).toBe(false);
    expect(formToRuntime(form, runtime)).toEqual(runtime);
  });

  test('scopeTools uses the object shape; off canonicalizes to the plain list', () => {
    const scoped = { skills: { items: ['a'], scopeTools: true } };
    const form = runtimeToForm(scoped);
    expect(form.scopeTools).toBe(true);
    expect(formToRuntime(form, scoped)).toEqual(scoped);
    expect(formToRuntime({ ...form, scopeTools: false }, scoped)).toEqual({ skills: ['a'] });
    expect(runtimeToForm({ skills: { items: ['a'], scopeTools: false } }).scopeTools).toBe(false);
  });

  test('no items → no skills key; other keys (guardrails, retrieval) untouched', () => {
    const existing = { skills: ['a'], guardrails: { maxSentences: 2 }, retrieval: { minRelevance: 0.3 } };
    const form = { ...runtimeToForm(existing), skills: [] };
    expect(formToRuntime(form, existing)).toEqual({ guardrails: { maxSentences: 2 }, retrieval: { minRelevance: 0.3 } });
  });

  test('unknown items and extra inline keys survive', () => {
    const runtime = { skills: [42, { ...inline, version: 2 }] } as never;
    expect(formToRuntime(runtimeToForm(runtime), runtime)).toEqual(runtime);
  });

  test('library multi-select keeps positions and appends new picks', () => {
    const items = runtimeToForm({ skills: ['a', inline, 'b'] }).skills;
    const next = withLibrarySlugs(items, ['b', 'c']);
    expect(next.map((s) => (s.kind === 'library' ? s.slug : 'inline'))).toEqual(['inline', 'b', 'c']);
    expect(librarySkillSlugs(next)).toEqual(['b', 'c']);
  });

  test('validation and server error paths', () => {
    const form: RuntimeFormState = {
      ...EMPTY_RUNTIME_FORM,
      skills: [
        { kind: 'library', slug: 'a' },
        { kind: 'library', slug: 'a' },
        { kind: 'inline', name: '', description: '', content: '' }
      ]
    };
    expect(validateRuntimeForm(form)).toEqual({
      'skills[1]': "'a' is listed twice",
      'skills[2].name': 'Name this skill',
      'skills[2].description': 'Say when to use this skill',
      'skills[2].content': 'Write the skill instructions'
    });
    const routed = routingFieldError({ field: 'runtime.skills[0]', message: 'runtime.skills[0]: unknown skill' });
    expect(routed).toEqual({ target: 'runtime', path: 'skills[0]', message: 'unknown skill' });
    expect(
      skillErrors({ 'skills[0]': 'x', 'skills.items[2].name': 'y', skills: 'z', 'directTool.tool': 'w' })
    ).toEqual({ byItem: { 0: ['x'], 2: ['y'] }, general: ['z'] });
  });
});

describe('runtime.retrieval', () => {
  const retrieval = {
    queryTransform: { enabled: true, modelConfig: 'model-a', historyTurns: 5 },
    minRelevance: 0.3,
    weakHitThreshold: 0.55,
    llmRerankModelConfigId: 'model-b'
  };

  test('round trip keeps every retrieval value', () => {
    const form = runtimeToForm({ retrieval });
    expect(form.queryTransformEnabled).toBe(true);
    expect(form.queryTransformModelConfig).toBe('model-a');
    expect(form.queryTransformHistoryTurns).toBe(5);
    expect(formToRuntime(form)).toEqual({ retrieval });
  });

  test('empty fields are omitted, and nothing set drops retrieval', () => {
    expect(formToRuntime({ ...EMPTY_RUNTIME_FORM, minRelevance: 0.2 })).toEqual({ retrieval: { minRelevance: 0.2 } });
    expect(formToRuntime({ ...EMPTY_RUNTIME_FORM, queryTransformEnabled: true })).toEqual({
      retrieval: { queryTransform: { enabled: true } }
    });
    const cleared: RuntimeFormState = {
      ...runtimeToForm({ retrieval }),
      queryTransformEnabled: false,
      queryTransformModelConfig: '',
      queryTransformHistoryTurns: null,
      minRelevance: null,
      weakHitThreshold: null,
      llmRerankModelConfigId: ''
    };
    expect(formToRuntime(cleared, { retrieval })).toBeNull();
  });

  test('unknown retrieval keys are preserved', () => {
    const existing = { retrieval: { minRelevance: 0.4, futureKey: 'x' } };
    expect(formToRuntime(runtimeToForm(existing), existing)).toEqual(existing);
  });

  test('validation ranges use the backend paths', () => {
    expect(
      validateRuntimeForm({
        ...EMPTY_RUNTIME_FORM,
        queryTransformEnabled: true,
        queryTransformHistoryTurns: 21,
        minRelevance: 1.5,
        weakHitThreshold: -0.1
      })
    ).toEqual({
      'retrieval.queryTransform.historyTurns': 'A whole number from 1 to 20',
      'retrieval.minRelevance': 'A number from 0 to 1',
      'retrieval.weakHitThreshold': 'A number from 0 to 1'
    });
    expect(
      routingFieldError({ field: 'runtime.retrieval.minRelevance', message: 'runtime.retrieval.minRelevance: must be <= 1' })
    ).toEqual({ target: 'runtime', path: 'retrieval.minRelevance', message: 'must be <= 1' });
  });
});

describe('runtime.routing', () => {
  test('hop-cap fallback round trip; blank drops routing, unknown keys stay', () => {
    const runtime = { routing: { hopCapFallbackMessage: 'Let me get someone to help you.' } };
    const form = runtimeToForm(runtime);
    expect(form.hopCapFallbackMessage).toBe('Let me get someone to help you.');
    expect(formToRuntime(form)).toEqual(runtime);
    expect(formToRuntime({ ...form, hopCapFallbackMessage: '  ' }, runtime)).toBeNull();
    const existing = { routing: { hopCapFallbackMessage: 'x', futureKey: 1 } };
    expect(formToRuntime({ ...runtimeToForm(existing), hopCapFallbackMessage: '' }, existing)).toEqual({
      routing: { futureKey: 1 }
    });
  });

  test('length limit and backend error path', () => {
    expect(validateRuntimeForm({ ...EMPTY_RUNTIME_FORM, hopCapFallbackMessage: 'a'.repeat(2001) })).toEqual({
      'routing.hopCapFallbackMessage': 'At most 2000 characters'
    });
    expect(
      routingFieldError({ field: 'runtime.routing.hopCapFallbackMessage', message: 'must not be blank' })
    ).toEqual({ target: 'runtime', path: 'routing.hopCapFallbackMessage', message: 'must not be blank' });
  });
});
