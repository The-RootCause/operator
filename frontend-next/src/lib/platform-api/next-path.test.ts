/// <reference types="bun-types" />
import { describe, expect, test } from 'bun:test';
import { loginPathWithNext, safeNextPath } from './next-path';

describe('safeNextPath', () => {
  test('keeps same-origin paths with query and hash', () => {
    expect(safeNextPath('/orgs/abc/settings')).toBe('/orgs/abc/settings');
    expect(safeNextPath('/orgs/abc/settings?tab=sso#x')).toBe('/orgs/abc/settings?tab=sso#x');
  });

  test('rejects anything that could leave the origin', () => {
    for (const bad of [
      'https://evil.example/',
      '//evil.example/x',
      '/\\evil.example',
      '/%5C%5Cevil.example',
      'javascript:alert(1)',
      'orgs/abc',
      '/orgs\u0000/x',
      ' /orgs'
    ]) {
      const out = safeNextPath(bad);
      if (out !== null) expect(new URL(out, 'http://app.test').origin).toBe('http://app.test');
    }
    expect(safeNextPath('https://evil.example/')).toBeNull();
    expect(safeNextPath('//evil.example/x')).toBeNull();
    expect(safeNextPath('/\\evil.example')).toBeNull();
    expect(safeNextPath('javascript:alert(1)')).toBeNull();
    expect(safeNextPath(null)).toBeNull();
    expect(safeNextPath('')).toBeNull();
  });

  test('never loops back into the sign-in flow', () => {
    expect(safeNextPath('/login')).toBeNull();
    expect(safeNextPath('/login?next=/x')).toBeNull();
    expect(safeNextPath('/auth/sso/acme')).toBeNull();
    expect(safeNextPath('/logout')).toBeNull();
    expect(safeNextPath('/oauth2/authorization/x')).toBeNull();
  });
});

describe('loginPathWithNext', () => {
  test('carries a safe destination', () => {
    expect(loginPathWithNext('/orgs/abc/settings?tab=sso')).toBe('/login?next=%2Forgs%2Fabc%2Fsettings%3Ftab%3Dsso');
  });

  test('drops unsafe or trivial destinations', () => {
    expect(loginPathWithNext('//evil.example')).toBe('/login');
    expect(loginPathWithNext('/')).toBe('/login');
    expect(loginPathWithNext(null)).toBe('/login');
  });

  test('adds extra params', () => {
    expect(loginPathWithNext('/orgs/a', { error: 'session_expired' })).toBe('/login?next=%2Forgs%2Fa&error=session_expired');
  });
});
