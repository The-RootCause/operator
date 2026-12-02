export class ApiError extends Error {
  constructor(
    public status: number,
    public body?: unknown,
    message?: string
  ) {
    super(message ?? `Request failed with status ${status}`);
    this.name = 'ApiError';
  }
}

/** The copy every 403 shows when the backend didn't send its own message. */
export const FORBIDDEN_MESSAGE = "You don't have the role required for this action.";

/**
 * The HTTP status behind any error this app's API layers throw, or `undefined` for a non-HTTP
 * failure (network down, a bug). Understands all three shapes:
 *
 * - `ApiError` (`client.ts`'s `apiFetch`, `server.ts`'s `serverApiFetch`) → `.status`;
 * - a `platformApi` (openapi-fetch) error body → `.httpStatus`, stamped on every non-2xx body by
 *   `typed-client.ts`'s `errorStatusMiddleware`;
 * - anything else carrying a numeric `status`.
 */
export function getHttpStatus(error: unknown): number | undefined {
  if (error instanceof ApiError) return error.status;
  if (error && typeof error === 'object') {
    const e = error as { httpStatus?: unknown; status?: unknown };
    if (typeof e.httpStatus === 'number') return e.httpStatus;
    if (typeof e.status === 'number') return e.status;
  }
  return undefined;
}

export type ApiErrorKind = 'unauthorized' | 'forbidden' | 'not-found' | 'client' | 'server' | 'unknown';

/**
 * 401 → signed out; 403 → signed in but the org role is too low (`@orgAccess.atLeast(...)`);
 * 404 → the id doesn't exist **or** belongs to an org the caller isn't in (`OrgAccessInterceptor`
 * deliberately answers both with 404, see infra/CLAUDE.md "Org authorization"); other 4xx → the
 * request itself; 5xx → the server; anything without a status → `unknown`.
 */
export function classifyApiError(error: unknown): ApiErrorKind {
  const status = getHttpStatus(error);
  if (status === undefined) return 'unknown';
  if (status === 401) return 'unauthorized';
  if (status === 403) return 'forbidden';
  if (status === 404) return 'not-found';
  return status < 500 ? 'client' : 'server';
}

export const isNotFoundError = (error: unknown): boolean => getHttpStatus(error) === 404;
export const isForbiddenError = (error: unknown): boolean => getHttpStatus(error) === 403;
export const isUnauthorizedError = (error: unknown): boolean => getHttpStatus(error) === 401;

/**
 * A field-scoped error body from `GlobalExceptionHandler` — `{errorCode, message, field}` for a 400
 * `InvalidFieldException`, a 409 `FieldConflictException`, or a 409 unique-constraint violation
 * (e.g. `{field: "slug", message: "A project with this slug already exists…"}`). `field` is the
 * request-body property name, so callers can map it straight onto a form field.
 */
export interface ApiFieldError {
  field: string;
  message: string;
  errorCode?: string;
}

/** Narrows a thrown `platformApi`/`apiFetch` error to an {@link ApiFieldError}, or `null`. */
export function getFieldError(error: unknown): ApiFieldError | null {
  const body = error instanceof ApiError ? error.body : error;
  if (
    body &&
    typeof body === 'object' &&
    'field' in body &&
    typeof body.field === 'string' &&
    'message' in body &&
    typeof body.message === 'string'
  ) {
    const errorCode = 'errorCode' in body && typeof body.errorCode === 'string' ? body.errorCode : undefined;
    return { field: body.field, message: body.message, errorCode };
  }
  return null;
}

/**
 * `platformApi` (the `openapi-fetch` typed client — see `typed-client.ts`) throws the raw parsed
 * JSON error body on a non-2xx response (`{errorCode, message, httpStatus}` per
 * `GlobalExceptionHandler` + `errorStatusMiddleware`), not an `Error` instance. Any
 * `error instanceof Error` check or bare `String(error)`/template-literal coercion on that value
 * renders the literal string `"[object Object]"` instead of a real message — first diagnosed in
 * `merge/components/merge-view.tsx`'s merge-preview error state, extracted here so every other
 * `platformApi` call site can reuse it instead of re-deriving the same unwrapping logic.
 *
 * A 403 without its own message reads as the role message rather than the caller's generic
 * fallback — retrying a 403 never helps.
 */
export function getErrorMessage(error: unknown, fallback = 'Something went wrong.'): string {
  const source = error instanceof ApiError ? error.body : error;
  if (source && typeof source === 'object' && 'message' in source) {
    const m = (source as { message?: unknown }).message;
    if (typeof m === 'string' && m) return m;
  }
  if (isForbiddenError(error)) return FORBIDDEN_MESSAGE;
  return fallback;
}

/**
 * A UI write into a protected gitless environment: 409 `ENVIRONMENT_PROTECTED` (it only changes by
 * merging another environment into it — docs/gitless.md "Protected environments").
 */
export function isEnvironmentProtectedError(error: unknown): boolean {
  const source = error instanceof ApiError ? error.body : error;
  return !!source && typeof source === 'object' && (source as { errorCode?: unknown }).errorCode === 'ENVIRONMENT_PROTECTED';
}

/**
 * For mutation `onError` toasts: a 403 shows the role message (never "Try again") and a protected
 * environment says why; anything else keeps the caller's own copy, e.g.
 * `toast.error(mutationErrorMessage(err, "Couldn't create project. Try again."))`.
 */
export function mutationErrorMessage(error: unknown, fallback: string): string {
  if (isEnvironmentProtectedError(error)) return getErrorMessage(error, fallback);
  return isForbiddenError(error) ? getErrorMessage(error, FORBIDDEN_MESSAGE) : fallback;
}
