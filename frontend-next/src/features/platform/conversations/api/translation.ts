'use client';

// `POST /api/v1/conversations/{id}/translate` (backend `ConversationTranslationController` →
// `ConversationTranslationService`): body `{messageIds, targetLanguage}` (≤ 20 ids, language default
// `en`) → `{targetLanguage, translations: [{messageId, text, sourceLanguage, unchanged, cached}]}`.
// The project's cheapest chat model does the work; the backend caches per message + language, so
// asking again is free. 409 `NO_CHAT_MODEL` when the project has no usable chat model, 502
// `TRANSLATION_FAILED` when the model call fails or times out (`platform.translation.timeout`). Typed through the generated spec.

import { queryOptions } from '@tanstack/react-query';
import { platformApi } from '@/lib/platform-api/typed-client';
import { conversationKeys } from './queries';

export interface MessageTranslation {
  messageId: string;
  text: string;
  /** Detected language of the original (BCP 47), when the model reported one. */
  sourceLanguage: string | null;
  /** The original already was in the target language — nothing to flip to. */
  unchanged: boolean;
  cached: boolean;
}

export interface TranslateResponse {
  targetLanguage: string;
  translations: MessageTranslation[];
}

export async function translateMessages(
  conversationId: string,
  messageIds: string[],
  targetLanguage = 'en',
  signal?: AbortSignal
): Promise<TranslateResponse> {
  const { data, error } = await platformApi.POST('/api/v1/conversations/{id}/translate', {
    params: { path: { id: conversationId } },
    body: { messageIds, targetLanguage },
    signal
  });
  if (error) throw error;
  return data as unknown as TranslateResponse;
}

/** Every translation query of one conversation (the breaker cancels / clears them together). */
export const translationQueryPrefix = (conversationId: string) =>
  [...conversationKeys.all, 'translation', conversationId] as const;

/** One message's translation — fetched lazily (only once the message scrolls into view). */
export const messageTranslationQueryOptions = (
  conversationId: string,
  messageId: string,
  targetLanguage = 'en'
) =>
  queryOptions({
    queryKey: [...translationQueryPrefix(conversationId), messageId, targetLanguage] as const,
    // The abort signal lets the breaker cancel calls still in flight when it trips.
    queryFn: async ({ signal }) => {
      const res = await translateMessages(conversationId, [messageId], targetLanguage, signal);
      return res.translations.find((t) => t.messageId === messageId) ?? null;
    },
    // A message's translation doesn't change; the backend cache makes refetches free anyway.
    staleTime: Infinity,
    gcTime: 30 * 60 * 1000,
    retry: false
  });
