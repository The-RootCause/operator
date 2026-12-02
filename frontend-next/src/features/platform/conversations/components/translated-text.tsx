'use client';

// Transcript translation (docs/transcript-translation.md): when the Transcript tab's "Translate"
// switch is on, each message bubble shows ONLY its English translation, with a small
// "Show original" / "Show translation" flip — never both texts stacked. Translation is lazy per
// message: nothing is requested until the bubble scrolls into view (IntersectionObserver), and the
// backend caches per message + language, so scrolling back is free.
//
// The provider is a per-conversation circuit breaker (`lib/translation-availability.ts`): the
// project's utility model is pre-checked when the switch turns on (no effective model → no
// translate call at all), and the first translate call answering 409 NO_CHAT_MODEL or 5xx /
// network failure marks translation unavailable. Every bubble's query is then disabled, in-flight
// ones are cancelled, bubbles show their original text without a spinner, and ONE notice above the
// transcript says why (link to Models & data; "Retry" for transient failures).

import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode
} from 'react';
import Link from 'next/link';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import { utilityModelQueryOptions } from '@/features/platform/connections/api/utility-model';
import { messageTranslationQueryOptions, translationQueryPrefix } from '../api/translation';
import {
  availabilityFromUtilityModel,
  classifyTranslationError,
  translationNotice,
  translationPhase,
  tripBreaker,
  type TranslationPhase,
  type TranslationUnavailable
} from '../lib/translation-availability';

interface TranslationSettings {
  conversationId: string | null;
  phase: TranslationPhase;
  targetLanguage: string;
  /** Feeds a failed translate call to the breaker; per-message errors stay with the bubble. */
  report: (error: unknown) => void;
}

const TranslationContext = createContext<TranslationSettings>({
  conversationId: null,
  phase: 'off',
  targetLanguage: 'en',
  report: () => {}
});

export function TranscriptTranslationProvider({
  conversationId,
  projectId,
  modelsHref,
  enabled,
  targetLanguage = 'en',
  children
}: {
  conversationId: string;
  /** For the utility-model pre-check; without it the translate calls alone decide. */
  projectId?: string;
  /** The project's Models & data page, linked from the "unavailable" notice. */
  modelsHref?: string;
  enabled: boolean;
  targetLanguage?: string;
  children: ReactNode;
}) {
  const queryClient = useQueryClient();
  const [tripped, setTripped] = useState<TranslationUnavailable | null>(null);
  // Turning the switch off resets the breaker, so turning it back on starts over (state adjusted
  // during render — React's documented alternative to a reset effect).
  const [wasEnabled, setWasEnabled] = useState(enabled);
  if (wasEnabled !== enabled) {
    setWasEnabled(enabled);
    if (!enabled) setTripped(null);
  }

  const utility = useQuery({
    ...utilityModelQueryOptions(projectId ?? ''),
    enabled: enabled && Boolean(projectId),
    retry: false
  });
  const unavailable = tripBreaker(
    tripped,
    enabled ? availabilityFromUtilityModel(utility.data) : null
  );
  const utilityChecked = !projectId || utility.isSuccess || utility.isError;
  const phase = translationPhase({ enabled, utilityChecked, unavailable });

  // Tripped: abort whatever translate calls of this conversation are still in flight.
  const prefix = useMemo(() => translationQueryPrefix(conversationId), [conversationId]);
  useEffect(() => {
    if (phase === 'unavailable') void queryClient.cancelQueries({ queryKey: prefix });
  }, [phase, prefix, queryClient]);

  const report = useCallback((error: unknown) => {
    const reason = classifyTranslationError(error);
    if (reason) setTripped((current) => tripBreaker(current, reason));
  }, []);

  const retry = useCallback(() => {
    // Forget the failed calls so the visible bubbles ask again, and re-run the pre-check.
    queryClient.removeQueries({ queryKey: prefix, predicate: (q) => q.state.status === 'error' });
    if (projectId)
      void queryClient.invalidateQueries({
        queryKey: utilityModelQueryOptions(projectId).queryKey
      });
    setTripped(null);
  }, [prefix, projectId, queryClient]);

  const value = useMemo(
    () => ({ conversationId, phase, targetLanguage, report }),
    [conversationId, phase, targetLanguage, report]
  );

  return (
    <TranslationContext.Provider value={value}>
      <div className='flex min-h-0 flex-1 flex-col'>
        {phase === 'unavailable' && unavailable && (
          <TranslationUnavailableNotice
            state={unavailable}
            modelsHref={modelsHref}
            onRetry={retry}
          />
        )}
        {children}
      </div>
    </TranslationContext.Provider>
  );
}

/** The one notice (not one per bubble) shown above the transcript while translation is unavailable. */
function TranslationUnavailableNotice({
  state,
  modelsHref,
  onRetry
}: {
  state: TranslationUnavailable;
  modelsHref?: string;
  onRetry: () => void;
}) {
  const notice = translationNotice(state);
  return (
    <div
      role='status'
      className='border-warning-border bg-warning-soft text-warning-text flex shrink-0 flex-wrap items-center gap-x-3 gap-y-1.5 border-b px-4 py-2.5 text-meta md:px-8'
    >
      <Icons.warning size={16} className='shrink-0' />
      <div className='flex min-w-0 flex-1 flex-col'>
        <span className='font-medium'>{notice.title}</span>
        <span className='text-caption' title={state.detail ?? undefined}>
          {notice.body}
        </span>
      </div>
      <div className='flex shrink-0 items-center gap-3'>
        {modelsHref && (
          <Link href={modelsHref} className='font-medium underline underline-offset-2'>
            Open Models &amp; data
          </Link>
        )}
        {notice.retryable && (
          <button
            type='button'
            onClick={onRetry}
            className='flex cursor-pointer items-center gap-1 font-medium underline-offset-2 hover:underline'
          >
            <Icons.refresh size={14} />
            Retry
          </button>
        )}
      </div>
    </div>
  );
}

/** True once the element has been on screen (stays true — no re-fetch churn while scrolling). */
function useSeen<T extends Element>(active: boolean) {
  const ref = useRef<T>(null);
  const [seen, setSeen] = useState(false);
  // Without IntersectionObserver (very old browsers), every message counts as visible.
  const observable = typeof IntersectionObserver !== 'undefined';
  useEffect(() => {
    if (!active || seen || !observable) return;
    const el = ref.current;
    if (!el) return;
    const observer = new IntersectionObserver(
      (entries) => {
        if (entries.some((e) => e.isIntersecting)) {
          setSeen(true);
          observer.disconnect();
        }
      },
      { rootMargin: '200px 0px' }
    );
    observer.observe(el);
    return () => observer.disconnect();
  }, [active, seen, observable]);
  return { ref, seen: seen || !observable };
}

function errorMessage(error: unknown): string {
  if (
    error &&
    typeof error === 'object' &&
    'message' in error &&
    typeof (error as { message: unknown }).message === 'string'
  ) {
    return (error as { message: string }).message;
  }
  return 'Translation is unavailable right now.';
}

/**
 * A message's text, translated when the Transcript's "Translate" switch is on. Renders inline
 * (inside the caller's bubble): the text, then a one-line flip control when a real translation
 * exists. `tone` picks contrast for dark (user) vs light (agent) bubbles.
 */
export function TranslatedText({
  messageId,
  content,
  tone = 'default'
}: {
  messageId: string | null | undefined;
  content: string;
  tone?: 'default' | 'inverse';
}) {
  const { conversationId, phase, targetLanguage, report } = useContext(TranslationContext);
  // While the utility-model pre-check runs the bubble waits (original text, no spinner); once
  // translation is unavailable it is plain text.
  const canTranslate =
    (phase === 'available' || phase === 'checking') &&
    Boolean(conversationId && messageId) &&
    content.trim().length > 0;
  const { ref, seen } = useSeen<HTMLSpanElement>(canTranslate);
  const [showOriginal, setShowOriginal] = useState(false);
  const query = useQuery({
    ...messageTranslationQueryOptions(conversationId ?? '', messageId ?? '', targetLanguage),
    enabled: canTranslate && phase === 'available' && seen
  });
  useEffect(() => {
    if (query.error) report(query.error);
  }, [query.error, report]);

  if (!canTranslate) return <>{content}</>;

  const translation = query.data;
  const translated = translation && !translation.unchanged;
  const text = translated && !showOriginal ? translation.text : content;
  const meta = cn(
    'mt-1.5 flex items-center gap-1 text-caption',
    tone === 'inverse' ? 'text-primary-foreground/80' : 'text-ink-4'
  );
  // Breaker-tripping errors are explained once by the provider's notice, not per bubble.
  const ownError = query.isError && !classifyTranslationError(query.error);

  return (
    <span ref={ref} className='block'>
      {text}
      {phase === 'available' && query.isFetching && !translation && (
        <span className={meta}>
          <Icons.spinner size={12} className='animate-spin' /> Translating…
        </span>
      )}
      {ownError && (
        <span className={meta} title={errorMessage(query.error)}>
          <Icons.translate size={12} /> Not translated: {errorMessage(query.error)}
        </span>
      )}
      {translated && (
        <span className={meta}>
          <Icons.translate size={12} />
          {showOriginal
            ? 'Original'
            : `Translated${translation.sourceLanguage ? ` from ${translation.sourceLanguage}` : ''}`}
          {' · '}
          <button
            type='button'
            className='cursor-pointer underline-offset-2 hover:underline'
            onClick={() => setShowOriginal((o) => !o)}
          >
            {showOriginal ? 'Show translation' : 'Show original'}
          </button>
        </span>
      )}
    </span>
  );
}
