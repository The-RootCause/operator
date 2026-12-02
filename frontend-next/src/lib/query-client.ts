import { QueryClient, defaultShouldDehydrateQuery, isServer } from '@tanstack/react-query';
import { getHttpStatus } from '@/lib/platform-api/errors';

/**
 * Never retry a 4xx: a 404 (unknown id / other org), 403 (role too low) or 401 (signed out) gives
 * the same answer every time, and three retries with backoff kept every page on its Suspense
 * skeleton for ~7s before the error surfaced. 408/429 and 5xx/network errors still
 * retry, twice.
 */
export function shouldRetryQuery(failureCount: number, error: unknown): boolean {
  const status = getHttpStatus(error);
  if (status !== undefined && status >= 400 && status < 500 && status !== 408 && status !== 429) return false;
  return failureCount < 2;
}

function makeQueryClient() {
  return new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 60 * 1000,
        retry: shouldRetryQuery
      },
      dehydrate: {
        shouldDehydrateQuery: (query) =>
          defaultShouldDehydrateQuery(query) || query.state.status === 'pending'
      }
    }
  });
}

let browserQueryClient: QueryClient | undefined = undefined;

export function getQueryClient() {
  if (isServer) {
    return makeQueryClient();
  } else {
    if (!browserQueryClient) browserQueryClient = makeQueryClient();
    return browserQueryClient;
  }
}
