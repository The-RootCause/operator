/** Wizard error wording: the real failure reason, and the Test step's request-failure message. */

const GENERIC_ERROR = 'Something went wrong. Try again.';

/**
 * The real reason a request failed, never a blanket "Something went wrong" when there is one:
 * a JSON error body's `message`/`detail`/`error`, or a plain-text body (openapi-fetch hands a
 * non-JSON error body over as a string — e.g. the Next proxy's own "Internal Server Error"), or a
 * network failure's message. HTML bodies are ignored (an error page, not a sentence).
 */
export function errorMessage(e: unknown, fallback = GENERIC_ERROR): string {
  if (typeof e === 'string') {
    const text = e.trim();
    return text && !text.startsWith('<') && text.length <= 300 ? text : fallback;
  }
  if (e && typeof e === 'object') {
    const o = e as { message?: unknown; detail?: unknown; error?: unknown };
    for (const v of [o.message, o.detail, o.error]) if (typeof v === 'string' && v) return v;
  }
  return fallback;
}

/** The backend bounds the draft test well under this; a failure after it means the request itself timed out. */
const TEST_SLOW_MS = 28_000;

/**
 * What the Test step shows when the draft test request itself failed (not a failed check — those
 * come back as a normal result). A failure after ~30 s is the request timing out between the
 * browser and the backend, so say that instead of echoing a bare "Internal Server Error".
 */
export function testErrorMessage(e: unknown, elapsedMs: number): string {
  const seconds = Math.round(elapsedMs / 1000);
  if (elapsedMs >= TEST_SLOW_MS) {
    return `The test didn’t answer within ${seconds} s, so the request was cut off. A model or the fallback is probably not responding: check that every model you turned on (and the fallback) is installed and reachable, or pick “No fallback”, then run the test again.`;
  }
  const detail = errorMessage(e, '');
  if (!detail || /^internal server error$/i.test(detail)) {
    return 'The server couldn’t run the test (internal error). Try again; if it keeps failing, check the backend logs.';
  }
  return detail;
}
