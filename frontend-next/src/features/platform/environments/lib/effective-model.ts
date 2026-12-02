import type { LlmModelConfig } from '@/types/platform';

/**
 * The model an agent actually runs on. An agent without a model of its own (e.g. the Oracle an
 * environment got before any model existed) runs on the project's default chat model, so it is
 * NOT "without a model" while such a default exists — the overview used to say it couldn't reply.
 */
export function effectiveAgentModel(
  agentModelConfigId: string | null | undefined,
  modelConfigs: LlmModelConfig[],
  options: ReadonlyArray<{ modelConfigId: string; role?: string | null }> | undefined
): { config: LlmModelConfig | null; inherited: boolean } {
  const own = agentModelConfigId
    ? (modelConfigs.find((c) => c.id === agentModelConfigId) ?? null)
    : null;
  if (own || agentModelConfigId) {
    return { config: own, inherited: false };
  }
  const defaultId = options?.find((o) => o.role === 'DEFAULT_CHAT')?.modelConfigId;
  const fallback = defaultId ? (modelConfigs.find((c) => c.id === defaultId) ?? null) : null;
  return { config: fallback, inherited: fallback !== null };
}
