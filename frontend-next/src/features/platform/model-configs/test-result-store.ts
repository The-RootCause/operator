'use client';

// A client-side-only cache of the last "Test connection" result per model config, keyed by id. Not
// part of the backend contract (`ModelTestResult` is never persisted server-side); purely so the
// list page can show a lightweight connection indicator for configs tested earlier in this
// session. Resets on reload.

import { create } from 'zustand';
import type { ModelTestResult } from '@/types/platform';

interface TestResultState {
  results: Record<string, { result: ModelTestResult; testedAt: number }>;
  setResult: (modelConfigId: string, result: ModelTestResult) => void;
}

export const useTestResultStore = create<TestResultState>((set) => ({
  results: {},
  setResult: (modelConfigId, result) =>
    set((state) => ({
      results: { ...state.results, [modelConfigId]: { result, testedAt: Date.now() } }
    }))
}));
