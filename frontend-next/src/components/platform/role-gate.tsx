'use client';

import { useOrgRole } from '@/hooks/use-org-role';
import type { OrgRole } from '@/lib/platform-api/org-role';
import { Tooltip } from 'antd';
import * as React from 'react';

/**
 * Wraps one admin-only control (an antd `Button` or anything taking `disabled`). When the caller's
 * org role is known to be below `role`, the control renders disabled with the reason as a tooltip
 * (`mode='disable'`, default) or not at all (`mode='hide'`). While the role is still loading the
 * control renders normally — the backend enforces the rule regardless.
 *
 * Roles per action: infra/CLAUDE.md "Org authorization" (ADMIN: project/environment create, merge,
 * traffic splits, webhooks, model configs, API keys, GitHub-app PUT, org PATCH; OWNER: SSO).
 */
export function RoleGate({
  role = 'ADMIN',
  orgId,
  mode = 'disable',
  children
}: {
  role?: OrgRole;
  orgId?: string;
  mode?: 'disable' | 'hide';
  children: React.ReactElement<{ disabled?: boolean }>;
}) {
  const access = useOrgRole(orgId);
  const reason = access.reason(role);
  if (!reason) return children;
  if (mode === 'hide') return null;
  return (
    <Tooltip title={reason}>
      {/* A disabled button fires no pointer events, so the tooltip needs a wrapper to hover. */}
      <span className='inline-flex cursor-not-allowed'>
        {React.cloneElement(children, { disabled: true })}
        <span className='sr-only'>{reason}</span>
      </span>
    </Tooltip>
  );
}
