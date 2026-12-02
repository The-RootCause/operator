/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import {
  availabilityFromUtilityModel,
  classifyTranslationError,
  translationNotice,
  translationPhase,
  tripBreaker
} from './translation-availability';

describe('classifyTranslationError', () => {
  test('409 NO_CHAT_MODEL means no model', () => {
    expect(
      classifyTranslationError({
        httpStatus: 409,
        errorCode: 'NO_CHAT_MODEL',
        message: 'Add one under Models.'
      })
    ).toEqual({ kind: 'no-model', detail: 'Add one under Models.' });
  });

  test('5xx and network failures mean failed', () => {
    expect(
      classifyTranslationError({ httpStatus: 502, errorCode: 'TRANSLATION_FAILED', message: 'x' })
        ?.kind
    ).toBe('failed');
    expect(classifyTranslationError({ httpStatus: 504, errorCode: 'SERVER_ERROR' })?.kind).toBe(
      'failed'
    );
    expect(classifyTranslationError(new TypeError('Failed to fetch'))).toEqual({
      kind: 'failed',
      detail: 'Failed to fetch'
    });
  });

  test('per-message errors do not trip the breaker', () => {
    expect(classifyTranslationError({ httpStatus: 400, errorCode: 'BAD_REQUEST' })).toBeNull();
    expect(classifyTranslationError({ httpStatus: 404, errorCode: 'NOT_FOUND' })).toBeNull();
    expect(classifyTranslationError({ httpStatus: 409, errorCode: 'CONFLICT' })).toBeNull();
  });
});

describe('breaker state', () => {
  test('no effective utility model goes straight to no-model', () => {
    expect(availabilityFromUtilityModel({ effectiveModelConfigId: null })).toEqual({
      kind: 'no-model',
      detail: null
    });
    expect(availabilityFromUtilityModel({ effectiveModelConfigId: 'm-1' })).toBeNull();
    expect(availabilityFromUtilityModel(undefined)).toBeNull();
  });

  test('the first reason wins', () => {
    const first = { kind: 'no-model' as const, detail: null };
    expect(tripBreaker(null, first)).toBe(first);
    expect(tripBreaker(first, { kind: 'failed', detail: 'later' })).toBe(first);
    expect(tripBreaker(null, null)).toBeNull();
  });

  test('phase gates requests', () => {
    const failed = { kind: 'failed' as const, detail: null };
    expect(translationPhase({ enabled: false, utilityChecked: true, unavailable: failed })).toBe(
      'off'
    );
    expect(translationPhase({ enabled: true, utilityChecked: false, unavailable: null })).toBe(
      'checking'
    );
    expect(translationPhase({ enabled: true, utilityChecked: true, unavailable: null })).toBe(
      'available'
    );
    expect(translationPhase({ enabled: true, utilityChecked: true, unavailable: failed })).toBe(
      'unavailable'
    );
  });

  test('notice copy and retry', () => {
    expect(translationNotice({ kind: 'no-model', detail: null })).toMatchObject({
      title: 'Translation unavailable — configure a utility model',
      retryable: false
    });
    expect(translationNotice({ kind: 'failed', detail: null })).toMatchObject({
      title: 'Translation failed — the utility model could not be reached',
      retryable: true
    });
  });
});
