/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import { orgRoleFrom, roleAtLeast } from './org-role';

describe('orgRoleFrom', () => {
  test('reads the role for the exact slug', () => {
    const roles = ['ROLE_ORG_acme_OWNER', 'ROLE_ORG_acme-dev_MEMBER'];
    expect(orgRoleFrom(roles, 'acme-dev')).toBe('MEMBER');
    expect(orgRoleFrom(roles, 'acme')).toBe('OWNER');
  });

  test('a slug that prefixes another does not match it', () => {
    expect(orgRoleFrom(['ROLE_ORG_acme-dev_ADMIN'], 'acme')).toBeNull();
  });

  test('slugs with underscores work', () => {
    expect(orgRoleFrom(['ROLE_ORG_my_org_ADMIN'], 'my_org')).toBe('ADMIN');
  });

  test('unknown slug, no roles, or junk → null', () => {
    expect(orgRoleFrom(undefined, 'acme')).toBeNull();
    expect(orgRoleFrom(['ROLE_ORG_acme_OWNER'], undefined)).toBeNull();
    expect(orgRoleFrom(['ROLE_ORG_acme_SUPERUSER'], 'acme')).toBeNull();
  });

  test('highest role wins if several are present', () => {
    expect(orgRoleFrom(['ROLE_ORG_acme_MEMBER', 'ROLE_ORG_acme_ADMIN'], 'acme')).toBe('ADMIN');
  });
});

describe('roleAtLeast', () => {
  test('matches the backend rank order OWNER ⊇ ADMIN ⊇ MEMBER', () => {
    expect(roleAtLeast('OWNER', 'ADMIN')).toBe(true);
    expect(roleAtLeast('ADMIN', 'ADMIN')).toBe(true);
    expect(roleAtLeast('MEMBER', 'ADMIN')).toBe(false);
    expect(roleAtLeast('ADMIN', 'OWNER')).toBe(false);
    expect(roleAtLeast(null, 'MEMBER')).toBe(false);
  });
});
