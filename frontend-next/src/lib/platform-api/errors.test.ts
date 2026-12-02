/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import { shouldRetryQuery } from '../query-client';
import { ApiError, FORBIDDEN_MESSAGE, classifyApiError, getErrorMessage, getHttpStatus, isEnvironmentProtectedError, mutationErrorMessage } from './errors';

describe('getHttpStatus / classifyApiError', () => {
  test('reads ApiError, stamped openapi-fetch bodies and bare status objects', () => {
    expect(getHttpStatus(new ApiError(404))).toBe(404);
    expect(getHttpStatus({ errorCode: 'NOT_FOUND', httpStatus: 404 })).toBe(404);
    expect(getHttpStatus({ status: 403 })).toBe(403);
    expect(getHttpStatus(new Error('network'))).toBeUndefined();
    expect(getHttpStatus(undefined)).toBeUndefined();
  });

  test('a merge-conflict body (status: "CONFLICT") is read by httpStatus, not its string status', () => {
    expect(getHttpStatus({ status: 'CONFLICT', httpStatus: 409 })).toBe(409);
  });

  test('classifies 401/403/404/4xx/5xx distinctly', () => {
    expect(classifyApiError({ httpStatus: 401 })).toBe('unauthorized');
    expect(classifyApiError({ httpStatus: 403 })).toBe('forbidden');
    expect(classifyApiError({ httpStatus: 404 })).toBe('not-found');
    expect(classifyApiError({ httpStatus: 400 })).toBe('client');
    expect(classifyApiError({ httpStatus: 502 })).toBe('server');
    expect(classifyApiError(new TypeError('Failed to fetch'))).toBe('unknown');
  });
});

describe('getErrorMessage / mutationErrorMessage', () => {
  test('prefers the backend message', () => {
    expect(getErrorMessage({ httpStatus: 400, message: 'Slug taken' })).toBe('Slug taken');
    expect(getErrorMessage(new ApiError(400, { message: 'Bad' }))).toBe('Bad');
  });

  test('a 403 without a message reads as the role message, never the generic fallback', () => {
    expect(getErrorMessage({ httpStatus: 403 }, 'Try again')).toBe(FORBIDDEN_MESSAGE);
    expect(mutationErrorMessage({ httpStatus: 403 }, "Couldn't create project. Try again.")).toBe(FORBIDDEN_MESSAGE);
  });

  test('non-403 mutation failures keep the caller copy', () => {
    expect(mutationErrorMessage({ httpStatus: 500 }, "Couldn't create project. Try again.")).toBe(
      "Couldn't create project. Try again."
    );
  });

  test('a protected environment says why instead of "Try again"', () => {
    const body = { httpStatus: 409, errorCode: 'ENVIRONMENT_PROTECTED', message: 'Environment is protected' };
    expect(isEnvironmentProtectedError(body)).toBe(true);
    expect(isEnvironmentProtectedError(new ApiError(409, body))).toBe(true);
    expect(isEnvironmentProtectedError({ httpStatus: 409, errorCode: 'STALE_BASE' })).toBe(false);
    expect(mutationErrorMessage(body, "Couldn't save. Try again.")).toBe('Environment is protected');
  });
});

describe('shouldRetryQuery', () => {
  test('never retries 4xx answers that cannot change', () => {
    for (const s of [400, 401, 403, 404, 409]) expect(shouldRetryQuery(0, { httpStatus: s })).toBe(false);
  });

  test('retries 5xx, 408/429 and network errors, at most twice', () => {
    expect(shouldRetryQuery(0, { httpStatus: 503 })).toBe(true);
    expect(shouldRetryQuery(0, { httpStatus: 429 })).toBe(true);
    expect(shouldRetryQuery(1, new TypeError('Failed to fetch'))).toBe(true);
    expect(shouldRetryQuery(2, { httpStatus: 503 })).toBe(false);
  });
});
