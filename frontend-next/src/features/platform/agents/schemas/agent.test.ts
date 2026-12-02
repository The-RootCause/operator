/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import { agentFormSchema } from './agent';

const valid = {
  name: 'Billing Specialist',
  description: '',
  instructionsText: 'You handle refunds.',
  modelConfigId: ''
};

describe('agentFormSchema', () => {
  test('an agent without a model of its own is valid (it runs on the project default)', () => {
    expect(agentFormSchema.safeParse(valid).success).toBe(true);
  });

  test('a picked model is still accepted', () => {
    expect(
      agentFormSchema.safeParse({ ...valid, modelConfigId: 'a9ec93e0-f92b-477a-a514-8834bc735a2c' })
        .success
    ).toBe(true);
  });

  test('name and instructions stay required', () => {
    const result = agentFormSchema.safeParse({ ...valid, name: '', instructionsText: '' });
    expect(result.success).toBe(false);
    const paths = result.success ? [] : result.error.issues.map((i) => i.path.join('.'));
    expect(paths).toEqual(['name', 'instructionsText']);
  });
});
