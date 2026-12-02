/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import type { LlmModelConfig } from '@/types/platform';
import { effectiveAgentModel } from './effective-model';

const qwen = { id: 'm-chat', modelName: 'qwen2.5:3b', provider: 'OLLAMA' } as LlmModelConfig;
const other = { id: 'm-other', modelName: 'gpt-x', provider: 'OPENAI' } as LlmModelConfig;
const configs = [qwen, other];
const options = [
  { modelConfigId: 'm-chat', role: 'DEFAULT_CHAT' },
  { modelConfigId: 'm-other', role: null }
];

describe('effectiveAgentModel', () => {
  test("an agent's own model wins", () => {
    expect(effectiveAgentModel('m-other', configs, options)).toEqual({
      config: other,
      inherited: false
    });
  });

  test('an agent without a model runs on the project default chat model', () => {
    expect(effectiveAgentModel(null, configs, options)).toEqual({ config: qwen, inherited: true });
  });

  test('no own model and no project default: no model', () => {
    expect(effectiveAgentModel(null, configs, [{ modelConfigId: 'm-chat', role: null }])).toEqual({
      config: null,
      inherited: false
    });
    expect(effectiveAgentModel(undefined, configs, undefined)).toEqual({
      config: null,
      inherited: false
    });
  });

  test('a dangling own model is not papered over by the default', () => {
    expect(effectiveAgentModel('m-deleted', configs, options)).toEqual({
      config: null,
      inherited: false
    });
  });
});
