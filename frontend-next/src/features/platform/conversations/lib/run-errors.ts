'use client';

import { useQueries, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import type { ConversationSummary, ConversationTimeline } from '@/types/platform';
import { conversationsQueryOptions, conversationTimelineQueryOptions } from '../api/queries';

/**
 * Classifies why conversation runs errored, from the real root `agent_invocation_end.error` strings
 * in each errored conversation's timeline (the provider's error body, e.g. OpenAI's
 * `{"error":{"code":"invalid_api_key",…},"status":401}`). Used by the environment overview's
 * "Errored runs" hint / "Needs attention" item and the org project cards' health line — nothing is
 * inferred beyond what the error text says.
 */
export type RunErrorKind = 'model_auth' | 'other';

export function classifyRunError(error: string): RunErrorKind {
  const e = error.toLowerCase();
  if (e.includes('invalid_api_key') || e.includes('incorrect api key') || e.includes('"status": 401') || e.includes('"status":401'))
    return 'model_auth';
  return 'other';
}

function rootErrors(timeline: ConversationTimeline): string[] {
  return timeline.events.flatMap((e) => (e.type === 'agent_invocation_end' && e.isRoot && e.error ? [e.error] : []));
}

export interface EnvRunErrors {
  /** Conversations in the window (undefined while loading). */
  conversations?: ConversationSummary[];
  errored: ConversationSummary[];
  /** Errored conversations whose timelines were inspected and every root error was a model-auth rejection. */
  authErrored: number;
  /** All inspected errored runs were model-auth rejections (and there was at least one). */
  allAuth: boolean;
  /** The most recent conversation errored on model auth — replies are currently failing. */
  latestIsAuth: boolean;
  ready: boolean;
}

const MAX_INSPECTED = 10;

/** Errored runs in an environment since `windowMs` ago (24h by default). */
export function useEnvRunErrors(envId: string | undefined, windowMs = 24 * 3600 * 1000): EnvRunErrors {
  const [since] = useState(() => new Date(Date.now() - windowMs).toISOString());
  const list = useQuery({ ...conversationsQueryOptions(envId ?? '', { from: since }), enabled: !!envId });
  const convs = list.data ?? [];
  const errored = convs.filter((c) => c.currentState?.toUpperCase() === 'ERRORED');
  const inspected = errored.slice(0, MAX_INSPECTED);
  const timelines = useQueries({ queries: inspected.map((c) => conversationTimelineQueryOptions(c.id)) });
  const kinds = timelines.map((t) => {
    if (!t.data) return null;
    const errs = rootErrors(t.data);
    return errs.length > 0 && errs.every((x) => classifyRunError(x) === 'model_auth') ? 'model_auth' : 'other';
  });
  const authErrored = kinds.filter((k) => k === 'model_auth').length;
  const ready = !!list.data && timelines.every((t) => !t.isLoading);
  const latest = convs.toSorted((a, b) => (b.createdAt ?? '').localeCompare(a.createdAt ?? ''))[0];
  const latestIdx = latest ? inspected.findIndex((c) => c.id === latest.id) : -1;

  return {
    conversations: list.data,
    errored,
    authErrored,
    allAuth: ready && inspected.length > 0 && authErrored === inspected.length,
    latestIsAuth: latestIdx >= 0 && kinds[latestIdx] === 'model_auth',
    ready
  };
}

const PROVIDER_LABEL: Record<string, string> = {
  OPENAI: 'OpenAI',
  ANTHROPIC: 'Anthropic',
  AZURE_OPENAI: 'Azure OpenAI',
  BEDROCK: 'Bedrock',
  OLLAMA: 'Ollama',
  OPENAI_COMPATIBLE: 'The model provider'
};

/** `OPENAI` → `OpenAI` (model-config provider enum → display name). */
export const providerLabel = (p: string | null | undefined) => (p && PROVIDER_LABEL[p]) || 'The model provider';

/**
 * One-line, human description of a recorded run error: a provider auth rejection reads
 * "OpenAI rejected the API key" (provider from the agent's model config); anything else falls back
 * to the caller's raw summary.
 */
export function describeRunError(error: string, provider: string | null | undefined, fallback: string): string {
  return classifyRunError(error) === 'model_auth' ? `${providerLabel(provider)} rejected the API key` : fallback;
}
