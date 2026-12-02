import { infiniteQueryOptions, queryOptions } from '@tanstack/react-query';
import type { FunctionRunDto, FunctionRunSummary } from '@/types/platform';
import {
  getConversationFunctionRuns,
  getFunction,
  getFunctionRun,
  getFunctionRuns,
  getFunctions
} from './service';

export const functionKeys = {
  all: ['functions'] as const,
  list: (envId: string) => [...functionKeys.all, 'list', envId] as const,
  detail: (envId: string, functionId: string) =>
    [...functionKeys.all, 'detail', envId, functionId] as const,
  runs: (envId: string, functionId: string) =>
    [...functionKeys.all, 'runs', envId, functionId] as const,
  run: (runId: string) => [...functionKeys.all, 'run', runId] as const,
  conversationRuns: (conversationId: string) =>
    [...functionKeys.all, 'conversation-runs', conversationId] as const
};

const POLL_MS = 2000;
const anyRunning = (runs: FunctionRunSummary[] | undefined) =>
  !!runs?.some((r) => r.status === 'RUNNING');

export const functionsQueryOptions = (envId: string) =>
  queryOptions({ queryKey: functionKeys.list(envId), queryFn: () => getFunctions(envId) });

/** Not gated on `'new'` — the editor opts out with `enabled: false`, same as `toolQueryOptions`. */
export const functionQueryOptions = (envId: string, functionId: string) =>
  queryOptions({
    queryKey: functionKeys.detail(envId, functionId),
    queryFn: () => getFunction(envId, functionId)
  });

export const RUNS_PAGE_SIZE = 50;

/** Paged by `before` = the oldest loaded run's `startedAt`; polls while any loaded run is RUNNING. */
export const functionRunsInfiniteQueryOptions = (envId: string, functionId: string) =>
  infiniteQueryOptions({
    queryKey: functionKeys.runs(envId, functionId),
    queryFn: ({ pageParam }) =>
      getFunctionRuns(envId, functionId, { limit: RUNS_PAGE_SIZE, before: pageParam }),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (last) =>
      last.length < RUNS_PAGE_SIZE ? undefined : last[last.length - 1]?.startedAt,
    refetchInterval: (q) => (anyRunning(q.state.data?.pages.flat()) ? POLL_MS : false)
  });

/** One run; polls every 2 s while it is still RUNNING. */
export const functionRunQueryOptions = (runId: string) =>
  queryOptions({
    queryKey: functionKeys.run(runId),
    queryFn: () => getFunctionRun(runId),
    refetchInterval: (q) =>
      (q.state.data as FunctionRunDto | undefined)?.status === 'RUNNING' ? POLL_MS : false
  });

export const conversationFunctionRunsQueryOptions = (conversationId: string) =>
  queryOptions({
    queryKey: functionKeys.conversationRuns(conversationId),
    queryFn: () => getConversationFunctionRuns(conversationId),
    refetchInterval: (q) => (anyRunning(q.state.data) ? POLL_MS : false)
  });
