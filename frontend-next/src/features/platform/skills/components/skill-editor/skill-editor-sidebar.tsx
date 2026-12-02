'use client';

import Link from 'next/link';
import { Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import { PanelCard } from '@/features/platform/agents/components/list-primitives';
import { ToolNameChip } from '../skills-table';
import type { SkillEditor } from './use-skill-editor';

/** Right column: tool gaps (existing skills only) and the "How skills work" explainer. */
export function SkillEditorSidebar({ editor }: { editor: SkillEditor }) {
  const { isCreate, gapsQuery, envBase } = editor;
  const gaps = (gapsQuery.data ?? []).filter((g) => g.missingTools.length > 0);
  return (
    <div className='flex min-w-0 flex-col gap-4 xl:sticky xl:top-4 xl:self-start'>
      {!isCreate && (
        <PanelCard
          title={
            <span className='inline-flex items-center gap-2'>
              <Icons.toolsCrossed size={16} className='text-ink-4' />
              Tool gaps
            </span>
          }
          bodyClassName='flex flex-col gap-3'
        >
          {gapsQuery.isLoading ? (
            <Skeleton active paragraph={{ rows: 2 }} title={false} />
          ) : gapsQuery.error ? (
            <span className='text-ink-4 text-meta'>Tool gaps aren&apos;t available.</span>
          ) : gaps.length === 0 ? (
            <span className='text-success-text inline-flex items-center gap-1.5 text-meta'>
              <Icons.circleCheck size={15} />
              Every agent using this skill has the tools it names.
            </span>
          ) : (
            <>
              <span className='text-warning-text inline-flex items-start gap-1.5 text-meta'>
                <Icons.warning size={15} className='mt-px shrink-0' />
                {gaps.length === 1 ? 'An agent uses' : `${gaps.length} agents use`} this skill
                without a tool it names.
              </span>
              <ul className='flex flex-col gap-2.5'>
                {gaps.map((g) => (
                  <li key={g.agentId} className='flex flex-col gap-1'>
                    <Link
                      href={`${envBase}/agents/${g.agentId}`}
                      className='text-ink font-medium hover:underline'
                    >
                      {g.agentName || g.agentSlug}
                    </Link>
                    <span className='flex flex-wrap gap-1'>
                      {g.missingTools.map((t) => (
                        <ToolNameChip key={t} name={t} missing />
                      ))}
                    </span>
                  </li>
                ))}
              </ul>
              <span className='text-ink-4 text-caption'>
                Grant the tools on each agent&apos;s page.
              </span>
            </>
          )}
        </PanelCard>
      )}
      <PanelCard title='How skills work' bodyClassName='text-ink-3 flex flex-col gap-2 text-meta'>
        <p>
          Agents list a skill in their Runtime settings. The model sees its name and description,
          and loads the instructions only when it decides the skill fits.
        </p>
        <p>
          With &ldquo;Scope tools to skills&rdquo; on, the tools a skill names stay hidden from the
          model until that skill is active.
        </p>
      </PanelCard>
    </div>
  );
}
