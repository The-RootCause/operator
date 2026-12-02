'use client';

import { Icons } from '@/components/icons';
import { Dropdown } from 'antd';
import type { MenuProps } from 'antd';
import Link from 'next/link';
import type { Agent } from '@/types/platform';

/**
 * Row "…" menu for the agents table. Every item is a navigation (edit/subagents are full
 * pages), so each wraps a `next/link`. "Conversations" deep-links to the env-level conversations list
 * pre-filtered by `?agentId=` (that page reads it via nuqs) — there is no per-agent conversations
 * route. No "Chat" item: chat is a Modal opened from the agent editor itself (`agent-form.tsx`).
 */
export function AgentCellAction({
  data,
  orgId,
  projectId,
  envId
}: {
  data: Agent;
  orgId: string;
  projectId: string;
  envId: string;
}) {
  const envBase = `/orgs/${orgId}/projects/${projectId}/env/${envId}`;
  const base = `${envBase}/agents/${data.id}`;

  const items: MenuProps['items'] = [
    {
      key: 'edit',
      label: <Link href={base}>Edit</Link>,
      icon: <Icons.edit size={14} />
    },
    {
      key: 'subagents',
      label: <Link href={`${base}/subagents`}>Subagents</Link>,
      icon: <Icons.hierarchy size={14} />
    },
    {
      key: 'conversations',
      label: <Link href={`${envBase}/conversations?agentId=${data.id}`}>Conversations</Link>,
      icon: <Icons.messages size={14} />
    }
  ];

  return (
    <Dropdown menu={{ items }} trigger={['click']} placement='bottomRight'>
      {/* Table row "…": an 18px more_horiz glyph in ink-4 (plain button, styled
          to the design's row-action chrome). */}
      <span>
        <button
          type='button'
          aria-label='Open menu'
          title='Open menu'
          className='text-ink-4 hover:bg-hover-wash hover:text-ink flex size-7 items-center justify-center rounded-nav transition-colors'
        >
          <Icons.dots size={18} />
        </button>
      </span>
    </Dropdown>
  );
}
