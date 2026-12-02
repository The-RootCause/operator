'use client';

import { Icons } from '@/components/icons';
import { Dropdown, Tooltip } from 'antd';
import type { SubNavItem } from '@/components/platform/ds';
import { SyncStatusPill } from '@/features/platform/agents/components/list-primitives';
import { cn } from '@/lib/utils';
import type { Tool } from '@/types/platform';
import type { ToolFormValues } from '../../schemas/tool';
import type { RunsWindow } from '../tool-runs-panel';
import { ToolKindTile } from '../tools-table';
import { TabLabel } from './labels';
import type { ToolTab } from './tool-editor-utils';

/**
 * White header band with tabs — bleeds to the PageContainer gutters: kind icon
 * tile, mono slug, sync status pill, description, the per-tab actions (runs window / Delete / Test
 * run), and the tab strip underneath.
 */
export function ToolEditorHeader({
  tool,
  isCreate,
  kind,
  httpUrl,
  name,
  description,
  tab,
  onTabChange,
  paramCount,
  runCount,
  granteeCount,
  runsWindow,
  onRunsWindowChange,
  onDeleteClick,
  onTestRunClick
}: {
  tool: Tool | undefined;
  isCreate: boolean;
  kind: ToolFormValues['kind'];
  httpUrl: string;
  name: string;
  description: string;
  tab: ToolTab;
  onTabChange: (tab: ToolTab) => void;
  paramCount: number;
  runCount: number | undefined;
  /** `undefined` while the grantee lookups are still loading. */
  granteeCount: number | undefined;
  runsWindow: RunsWindow;
  onRunsWindowChange: (window: RunsWindow) => void;
  onDeleteClick: () => void;
  onTestRunClick: () => void;
}) {
  const tabs: SubNavItem[] = [
    { key: 'overview', label: <TabLabel icon={<Icons.info size={17} />}>Overview</TabLabel> },
    {
      key: 'request',
      label: (
        <TabLabel icon={<Icons.send size={17} />}>
          {kind === 'JAVASCRIPT' ? 'Code' : 'Request'}
        </TabLabel>
      )
    },
    {
      key: 'parameters',
      label: <TabLabel icon={<Icons.adjustments size={17} />}>Parameters</TabLabel>,
      count: paramCount
    },
    ...(kind === 'HTTP'
      ? [
          {
            key: 'response',
            label: <TabLabel icon={<Icons.output size={17} />}>Response</TabLabel>
          }
        ]
      : []),
    ...(isCreate
      ? []
      : [
          {
            key: 'runs',
            label: <TabLabel icon={<Icons.history size={17} />}>Runs</TabLabel>,
            count: runCount
          },
          {
            key: 'access',
            label: <TabLabel icon={<Icons.apiKeys size={17} />}>Access</TabLabel>,
            count: granteeCount
          }
        ])
  ].map((t) => ({ ...t, active: t.key === tab, onClick: () => onTabChange(t.key as ToolTab) }));

  return (
    <div className='bg-card border-border -mx-4 -mt-6 mb-6 flex flex-col gap-4 border-b px-4 pt-[22px] md:-mx-8 md:-mt-7 md:px-8'>
      <div className='flex flex-wrap items-center gap-3.5'>
        <ToolKindTile
          kind={kind}
          binding={kind === 'HTTP' ? { url: httpUrl } : tool?.implementationBinding}
          size={44}
        />
        <div className='flex min-w-0 flex-1 flex-col gap-1'>
          <div className='flex items-center gap-2.5'>
            <h2 className='text-ink truncate font-mono text-2xl font-semibold tracking-tight'>
              {isCreate ? name.trim() || 'New tool' : tool?.slug}
            </h2>
            {tool && <SyncStatusPill status={tool.syncStatus} />}
            {isCreate && <SyncStatusPill status='DIRTY' />}
          </div>
          <p className='text-ink-3 truncate text-body'>
            {description || (isCreate ? 'Adds a new tool to this environment.' : 'No description.')}
          </p>
        </div>
        <div className='flex shrink-0 items-center gap-2'>
          {tab === 'runs' && (
            <Dropdown
              trigger={['click']}
              menu={{
                selectable: true,
                selectedKeys: [runsWindow],
                onClick: ({ key }) => onRunsWindowChange(key as RunsWindow),
                items: [
                  { key: '24h', label: 'Last 24 hours' },
                  { key: '7d', label: 'Last 7 days' }
                ]
              }}
            >
              <button
                type='button'
                className='border-border-strong bg-card text-ink hover:border-ink-6 inline-flex h-[34px] items-center gap-1.5 rounded-button border px-3 text-body font-medium whitespace-nowrap transition-colors'
              >
                <Icons.calendar size={17} />
                {runsWindow === '24h' ? 'Last 24 hours' : 'Last 7 days'}
              </button>
            </Dropdown>
          )}
          {/* Delete lives on the Overview tab only — the design's Request/Parameters/Runs headers
              carry just their own actions. */}
          {!isCreate && tab === 'overview' && (
            <Tooltip title='Delete tool'>
              <button
                type='button'
                onClick={onDeleteClick}
                aria-label='Delete tool'
                className='border-border-strong bg-card text-danger-text hover:border-danger-border inline-flex h-[34px] items-center rounded-button border px-2.5 transition-colors'
              >
                <Icons.trash size={17} />
              </button>
            </Tooltip>
          )}
          {tab !== 'runs' && (
            <button
              type='button'
              onClick={onTestRunClick}
              className='bg-primary text-primary-foreground hover:bg-primary-hover inline-flex h-[34px] items-center gap-1.5 rounded-button px-3.5 text-body font-medium whitespace-nowrap transition-colors'
            >
              <Icons.play size={17} />
              Test run
            </button>
          )}
        </div>
      </div>
      <nav className='text-ink-3 flex items-center gap-6 text-body max-lg:overflow-x-auto max-lg:[scrollbar-width:none]'>
        {tabs.map((t) => (
          <button
            key={t.key}
            type='button'
            onClick={t.onClick}
            className={cn(
              '-mb-px flex shrink-0 items-center gap-1.5 border-b-2 pb-[14px] whitespace-nowrap transition-colors',
              t.active
                ? 'border-primary text-ink font-medium [&_svg]:text-primary'
                : 'hover:text-ink border-transparent'
            )}
          >
            {t.label}
            {t.count != null && (
              <span
                className={cn(
                  'rounded-full px-1.5 text-caption font-normal',
                  t.active ? 'bg-primary-soft text-primary-text' : 'bg-sidebar text-ink-3'
                )}
              >
                {t.count}
              </span>
            )}
          </button>
        ))}
      </nav>
    </div>
  );
}
