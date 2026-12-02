/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import type { FunctionDefinition } from '@/types/platform';
import {
  buildRunParams,
  definitionHash,
  definitionToForm,
  emptyStep,
  fieldRowsToSchemaText,
  formToDefinition,
  locateIssue,
  nextStepId,
  schemaToFieldRows,
  stepTargets,
  textToValue,
  validateForm
} from './definition';

const SAMPLE: FunctionDefinition = {
  slug: 'classify-outcome',
  name: 'Classify outcome',
  description: 'Tags every finished transcript.',
  params: {
    language: { type: 'string', default: 'en', description: 'Output language' },
    minScore: { type: 'number' }
  },
  triggers: [{ on: 'transcript.ended', when: '$count(transcript.messages) > 2' }],
  startStepId: 'classify',
  steps: [
    {
      id: 'classify',
      type: 'llm',
      modelConfig: 'mc-1',
      system: 'You are a QA analyst.',
      prompt: 'Transcript:\n{{ transcript.text }}',
      temperature: 0,
      maxTokens: 800,
      output: {
        schema: {
          type: 'object',
          required: ['resolved'],
          properties: { resolved: { type: 'boolean' } }
        },
        retries: 1
      },
      next: 'route'
    },
    {
      id: 'route',
      type: 'switch',
      cases: [{ when: 'steps.classify.resolved = false', next: 'escalate' }],
      default: 'done'
    },
    {
      id: 'escalate',
      type: 'set_state',
      values: { needs_followup: true, reason: '{{ steps.classify.reason }}' },
      next: 'notify'
    },
    {
      id: 'notify',
      type: 'webhook',
      url: 'https://example.com/hooks',
      headers: { Authorization: '{{ secrets.TOKEN }}' },
      body: { transcriptId: '{{ transcript.id }}' },
      next: 'done'
    },
    // oxlint-disable-next-line unicorn/no-thenable -- `if.then` is the documented wire field
    { id: 'check', type: 'if', when: 'state.tier = "gold"', then: 'lookup', else: 'done' },
    {
      id: 'lookup',
      type: 'call_tool',
      tool: 'order-lookup',
      args: { orderId: '{{ state.orderId }}' },
      next: 'done'
    },
    {
      id: 'shape',
      type: 'transform',
      expression: "{ 'turns': $count(transcript.messages) }",
      next: 'done'
    },
    { id: 'done', type: 'end', output: '{{ steps.classify }}' }
  ]
};

describe('definition <-> form', () => {
  test('round-trips the documented example unchanged', () => {
    const back = formToDefinition(definitionToForm(SAMPLE));
    expect(definitionHash(back)).toBe(definitionHash(SAMPLE));
  });

  test('keeps unknown step and top-level keys', () => {
    const def = {
      ...SAMPLE,
      owner: 'qa',
      steps: [{ id: 'x', type: 'transform', expression: '1', timeoutMs: 50 }]
    } as FunctionDefinition;
    const back = formToDefinition(definitionToForm(def)) as FunctionDefinition & { owner?: string };
    expect(back.owner).toBe('qa');
    expect(back.steps[0].timeoutMs).toBe(50);
  });

  test('drops blank optional fields and the default POST method', () => {
    const form = definitionToForm({
      slug: 'a',
      steps: [{ id: 'w', type: 'webhook', url: 'https://x.test', method: 'POST' }]
    });
    const back = formToDefinition(form);
    expect(back).toEqual({
      slug: 'a',
      steps: [{ id: 'w', type: 'webhook', url: 'https://x.test' }]
    });
  });

  test('templated map values keep JSON literal types', () => {
    expect(textToValue('true')).toBe(true);
    expect(textToValue('42')).toBe(42);
    expect(textToValue('{{ state.x }}')).toBe('{{ state.x }}');
    expect(textToValue('{"a":1}')).toEqual({ a: 1 });
    expect(textToValue('hello')).toBe('hello');
  });

  test('param defaults are coerced by type', () => {
    const form = definitionToForm({ slug: 'a', steps: [] });
    form.params = [
      { uid: '1', name: 'n', type: 'integer', required: true, defaultText: '3', description: '' },
      {
        uid: '2',
        name: 'b',
        type: 'boolean',
        required: false,
        defaultText: 'false',
        description: ''
      }
    ];
    expect(formToDefinition(form).params).toEqual({
      n: { type: 'integer', required: true, default: 3 },
      b: { type: 'boolean', default: false }
    });
  });
});

describe('step targets + validation', () => {
  test('lists every outgoing reference by field', () => {
    const form = definitionToForm(SAMPLE);
    expect(stepTargets(form.steps[1])).toEqual([
      { field: 'cases[0].next', target: 'escalate' },
      { field: 'default', target: 'done' }
    ]);
    expect(stepTargets(form.steps[4])).toEqual([
      { field: 'then', target: 'lookup' },
      { field: 'else', target: 'done' }
    ]);
    expect(stepTargets(form.steps[7])).toEqual([]);
  });

  test('the documented example is structurally valid', () => {
    expect(validateForm(definitionToForm(SAMPLE))).toEqual([]);
  });

  test('flags unknown targets, duplicate ids, self-loops and a bad start step', () => {
    const form = definitionToForm({
      slug: 'Bad Slug',
      startStepId: 'nope',
      steps: [
        { id: 'a', type: 'transform', expression: '1', next: 'missing' },
        { id: 'a', type: 'transform', expression: '1' },
        { id: 'b', type: 'transform', expression: '1', next: 'b' }
      ]
    });
    const paths = validateForm(form).map((i) => i.path);
    expect(paths).toContain('slug');
    expect(paths).toContain('steps[0].next');
    expect(paths).toContain('steps[1].id');
    expect(paths).toContain('steps[2].next');
    expect(paths).toContain('startStepId');
  });

  test('llm step needs a model, prompt and an object-rooted schema', () => {
    const s = emptyStep('llm', 'x');
    s.structured = true;
    s.schemaText = '{"type":"string"}';
    const paths = validateForm({ ...definitionToForm({ slug: 'ok', steps: [] }), steps: [s] }).map(
      (i) => i.path
    );
    expect(paths).toEqual(['steps[0].modelConfig', 'steps[0].prompt', 'steps[0].output.schema']);
  });

  test('nextStepId avoids collisions', () => {
    expect(nextStepId('llm', [{ id: 'llm' }, { id: 'llm_2' }])).toBe('llm_3');
    expect(nextStepId('end', [{ id: 'llm' }])).toBe('end');
  });

  test('locateIssue understands several path styles', () => {
    const ids = ['classify', 'route'];
    expect(locateIssue('steps[1].cases[0].next', ids)).toEqual({
      section: 'steps',
      stepIndex: 1,
      field: 'cases.0.next'
    });
    expect(locateIssue('/steps/0/prompt', ids)).toEqual({
      section: 'steps',
      stepIndex: 0,
      field: 'prompt'
    });
    expect(locateIssue('steps.route.default', ids)).toEqual({
      section: 'steps',
      stepIndex: 1,
      field: 'default'
    });
    expect(locateIssue('slug', ids)).toEqual({ section: 'basics', field: 'slug' });
    expect(locateIssue('params.language.type', ids)).toEqual({
      section: 'params',
      field: 'language.type'
    });
    expect(locateIssue('somethingElse', ids)).toEqual({ section: 'other' });
  });
});

describe('schema field builder', () => {
  test('round-trips a flat schema', () => {
    const text = fieldRowsToSchemaText([
      { name: 'resolved', type: 'boolean', required: true, description: '' },
      { name: 'reason', type: 'string', required: false, description: 'Why' }
    ]);
    expect(schemaToFieldRows(text)).toEqual([
      { name: 'resolved', type: 'boolean', required: true, description: '' },
      { name: 'reason', type: 'string', required: false, description: 'Why' }
    ]);
  });

  test('refuses nested or non-object schemas', () => {
    expect(schemaToFieldRows('{"type":"object","properties":{"a":{"type":"object"}}}')).toBeNull();
    expect(schemaToFieldRows('{"type":"array"}')).toBeNull();
    expect(schemaToFieldRows('not json')).toBeNull();
  });
});

describe('run params', () => {
  test('coerces typed values, omits blanks and reports errors', () => {
    const params = SAMPLE.params;
    expect(buildRunParams(params, { language: 'fr', minScore: '0.5' })).toEqual({
      values: { language: 'fr', minScore: 0.5 },
      errors: {}
    });
    expect(buildRunParams(params, { language: '', minScore: 'abc' }).errors).toEqual({
      minScore: 'Not a valid number'
    });
    expect(buildRunParams({ x: { type: 'string', required: true } }, {}).errors).toEqual({
      x: 'Required'
    });
  });
});
