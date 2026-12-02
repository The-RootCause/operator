/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import {
  EMPTY_REPLY_CHECKS_FORM,
  applyGuardrails,
  formToGuardrails,
  guardrailsToForm,
  validateReplyChecksForm,
  type ReplyChecksFormState
} from './reply-checks';
import type { ReplyGuardrailOptions } from '@/types/platform';

const full: ReplyGuardrailOptions = {
  maxSentences: 3,
  languageMatch: { stateKey: 'language' },
  toolNarration: true,
  forbiddenPatterns: ['as an ai'],
  requiredPatterns: ['thank'],
  ordering: [{ pattern: 'goodbye', notBefore: 'order number' }],
  grounding: { modelConfigId: '00000000-0000-0000-0000-000000000001' },
  reprompt: { maxAttempts: 2, instruction: 'Answer in {{language}}.' }
};

const on = (patch: Partial<ReplyChecksFormState>): ReplyChecksFormState => ({
  ...EMPTY_REPLY_CHECKS_FORM,
  enabled: true,
  ...patch
});

describe('reply checks form', () => {
  test('no guardrails → switch off, and off → null', () => {
    const form = guardrailsToForm(undefined);
    expect(form).toEqual(EMPTY_REPLY_CHECKS_FORM);
    expect(formToGuardrails(form)).toBeNull();
  });

  test('round trip keeps every canonical value', () => {
    expect(formToGuardrails(guardrailsToForm(full))).toEqual(full);
    const simple: ReplyGuardrailOptions = { languageMatch: true, grounding: true };
    expect(formToGuardrails(guardrailsToForm(simple))).toEqual(simple);
  });

  test('canonical output omits false/empty values and the default reprompt', () => {
    expect(
      formToGuardrails(on({ toolNarration: true, maxAttempts: 1, instruction: '  ' }))
    ).toEqual({
      toolNarration: true
    });
    expect(formToGuardrails(on({ maxSentences: 2, maxAttempts: 0 }))).toEqual({
      maxSentences: 2,
      reprompt: { maxAttempts: 0 }
    });
    expect(formToGuardrails(on({ languageMatch: true, languageStateKey: ' lang ' }))).toEqual({
      languageMatch: { stateKey: 'lang' }
    });
  });

  test('switch on with no check set → nothing sent', () => {
    expect(formToGuardrails(on({}))).toBeNull();
    expect(formToGuardrails(on({ maxAttempts: 2, instruction: 'x' }))).toBeNull();
    expect(formToGuardrails({ ...guardrailsToForm(full), enabled: false })).toBeNull();
  });

  test('applyGuardrails replaces only the guardrails key', () => {
    const runtime = {
      inheritGuardrails: false,
      retrieval: { minRelevance: 0.4 },
      guardrails: { toolNarration: true as const }
    };
    expect(applyGuardrails(runtime, { maxSentences: 1 })).toEqual({
      inheritGuardrails: false,
      retrieval: { minRelevance: 0.4 },
      guardrails: { maxSentences: 1 }
    });
    expect(applyGuardrails(runtime, null)).toEqual({
      inheritGuardrails: false,
      retrieval: { minRelevance: 0.4 }
    });
    expect(applyGuardrails({ guardrails: { toolNarration: true } }, null)).toBeNull();
    expect(applyGuardrails(null, null)).toBeNull();
    expect(applyGuardrails(null, { toolNarration: true })).toEqual({
      guardrails: { toolNarration: true }
    });
  });

  test('validation mirrors the backend paths', () => {
    expect(validateReplyChecksForm({ ...EMPTY_REPLY_CHECKS_FORM, maxSentences: 99 })).toEqual({});
    expect(validateReplyChecksForm(guardrailsToForm(full))).toEqual({});
    const errors = validateReplyChecksForm(
      on({
        maxSentences: 51,
        languageMatch: true,
        languageStateKey: 'has space',
        forbiddenPatterns: ['ok', '(unclosed'],
        requiredPatterns: ['', 'x'.repeat(301)],
        ordering: [{ pattern: '', notBefore: '[' }],
        instruction: 'x'.repeat(2001)
      })
    );
    expect(Object.keys(errors).toSorted()).toEqual(
      [
        'runtime.guardrails.maxSentences',
        'runtime.guardrails.languageMatch.stateKey',
        'runtime.guardrails.forbiddenPatterns[1]',
        'runtime.guardrails.requiredPatterns[0]',
        'runtime.guardrails.requiredPatterns[1]',
        'runtime.guardrails.ordering[0].pattern',
        'runtime.guardrails.ordering[0].notBefore',
        'runtime.guardrails.reprompt.instruction'
      ].toSorted()
    );
    expect(
      validateReplyChecksForm(on({ maxSentences: 0 }))['runtime.guardrails.maxSentences']
    ).toBeDefined();
    expect(
      validateReplyChecksForm(on({ maxSentences: 2.5 }))['runtime.guardrails.maxSentences']
    ).toBeDefined();
    expect(
      validateReplyChecksForm(on({ forbiddenPatterns: Array.from({ length: 21 }, () => 'a') }))[
        'runtime.guardrails.forbiddenPatterns'
      ]
    ).toBeDefined();
  });
});
