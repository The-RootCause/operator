import { notFound } from 'next/navigation';
import { getHttpStatus } from './errors';
import { serverApiFetch } from './server';

/**
 * Server-side existence check for a route's own resource (org / project / environment / agent /
 * tool / conversation), called from that segment's layout or page so an unknown id becomes a real
 * Next `notFound()` — HTTP 404 and the in-shell not-found state — instead of a client component
 * crashing mid-render.
 *
 * - 404 (unknown id, or another org's — the backend answers both the same) and 400 (not even a
 *   UUID) → `notFound()`.
 * - `belongsTo(data)` returning `false` → `notFound()`: the URL nests the id under a parent it
 *   doesn't belong to (e.g. an environment of another project).
 * - Anything else (backend down, 5xx, 401 mid-session) → `null`: never block the render on a
 *   check; the page's own queries and error boundaries report those.
 */
export async function ensureFound<T>(path: string, belongsTo?: (data: T) => boolean): Promise<T | null> {
  let data: T;
  try {
    data = await serverApiFetch<T>(path);
  } catch (error) {
    const status = getHttpStatus(error);
    if (status === 404 || status === 400) notFound();
    return null;
  }
  if (data === undefined || data === null) notFound();
  if (belongsTo && !belongsTo(data)) notFound();
  return data;
}
