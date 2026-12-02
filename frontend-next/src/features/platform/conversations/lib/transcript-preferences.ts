// Per-viewer Transcript tab preferences remembered in localStorage: "Show steps" and "Translate".
// Every access is wrapped in try/catch — storage can be unavailable (private mode, blocked site
// data, SSR) and must never break the page; the default applies then.

import { useCallback, useSyncExternalStore } from 'react';

export const SHOW_STEPS_KEY = 'platform.transcript.showSteps';
export const TRANSLATE_KEY = 'platform.transcript.translate';

type StorageLike = Pick<Storage, 'getItem' | 'setItem'>;

function storage(): StorageLike | null {
  try {
    return typeof window === 'undefined' ? null : window.localStorage;
  } catch {
    return null;
  }
}

export function readBooleanPreference(key: string, fallback: boolean, store: StorageLike | null = storage()): boolean {
  try {
    const raw = store?.getItem(key);
    if (raw === 'true') return true;
    if (raw === 'false') return false;
    return fallback;
  } catch {
    return fallback;
  }
}

export function writeBooleanPreference(key: string, value: boolean, store: StorageLike | null = storage()): void {
  try {
    store?.setItem(key, value ? 'true' : 'false');
  } catch {
    // Storage full or blocked: the toggle still works for this page view.
  }
}

const listeners = new Set<() => void>();

function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  const onStorage = (e: StorageEvent) => {
    if (e.key === SHOW_STEPS_KEY || e.key === TRANSLATE_KEY) listener();
  };
  if (typeof window !== 'undefined') window.addEventListener('storage', onStorage);
  return () => {
    listeners.delete(listener);
    if (typeof window !== 'undefined') window.removeEventListener('storage', onStorage);
  };
}

/**
 * A remembered boolean toggle. The server render (and hydration) use `fallback`; the stored value
 * applies right after, without a hydration mismatch. Writes update every mounted user of the key.
 */
export function useBooleanPreference(key: string, fallback: boolean): [boolean, (value: boolean) => void] {
  const value = useSyncExternalStore(
    subscribe,
    () => readBooleanPreference(key, fallback),
    () => fallback
  );
  const set = useCallback(
    (next: boolean) => {
      writeBooleanPreference(key, next);
      listeners.forEach((l) => l());
    },
    [key]
  );
  return [value, set];
}
