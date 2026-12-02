import { describe, expect, test } from 'bun:test';
import { createEnvironmentSchema, createGitEnvironmentSchema } from './environment';

describe('create environment schemas', () => {
  test('a gitless project needs no branch', () => {
    expect(createEnvironmentSchema.safeParse({ name: 'Staging', branchName: '', writeMode: 'DIRECT' }).success).toBe(true);
  });

  test('a git-backed project still requires a branch', () => {
    const parsed = createGitEnvironmentSchema.safeParse({ name: 'Staging', branchName: '', writeMode: 'DIRECT' });
    expect(parsed.success).toBe(false);
    expect(parsed.error?.flatten().fieldErrors.branchName?.[0]).toBe('Branch name is required');
    expect(createGitEnvironmentSchema.safeParse({ name: 'Staging', branchName: 'staging', writeMode: 'DIRECT' }).success).toBe(true);
  });
});
