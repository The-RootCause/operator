'use client';

import { Button, Tooltip } from 'antd';
import { Icons } from '@/components/icons';
import { Mono } from '@/components/platform/ds';
import { SyncStatusPill } from '@/features/platform/agents/components/list-primitives';
import { SkillTile } from '../skills-table';
import type { SkillEditor } from './use-skill-editor';

/** White header band — tile, name, sync status, pending PR link, import / delete. */
export function SkillEditorHeader({ editor }: { editor: SkillEditor }) {
  const { form, isCreate, skill, fileInputRef, onImportFile, importing, setDeleteOpen } = editor;
  const title = form.name.trim() || form.slug.trim() || (isCreate ? 'New skill' : skill?.slug);
  return (
    <>
      {/* White header band — bleeds to the PageContainer gutters (same as the function editor). */}
      <div className='bg-card border-border -mx-4 -mt-6 mb-6 flex flex-col gap-4 border-b px-4 pt-[22px] pb-5 md:-mx-8 md:-mt-7 md:px-8'>
        <div className='flex flex-wrap items-center gap-3.5'>
          <SkillTile size={44} />
          <div className='flex min-w-0 flex-1 flex-col gap-1'>
            <div className='flex min-w-0 flex-wrap items-center gap-2.5'>
              <h2 className='text-ink truncate text-2xl font-semibold tracking-tight'>{title}</h2>
              {skill && <SyncStatusPill status={skill.syncStatus} />}
              {isCreate && <SyncStatusPill status='DIRTY' />}
              {skill?.pendingPrUrl && (
                <a
                  href={skill.pendingPrUrl}
                  target='_blank'
                  rel='noreferrer'
                  className='text-primary inline-flex items-center gap-1 text-meta font-medium'
                >
                  Pending pull request <Icons.externalLink size={13} />
                </a>
              )}
            </div>
            <p className='text-ink-3 flex min-w-0 items-center gap-2 text-body'>
              {form.slug && form.name && <Mono className='text-ink-4 shrink-0'>{form.slug}</Mono>}
              <span className='truncate'>
                {form.description ||
                  (isCreate
                    ? 'Instructions an agent loads when it needs them.'
                    : 'No description.')}
              </span>
            </p>
          </div>
          <input
            ref={fileInputRef}
            type='file'
            accept='.md,.markdown,text/markdown,text/plain'
            className='hidden'
            aria-hidden
            tabIndex={-1}
            onChange={(e) => void onImportFile(e.target.files?.[0])}
          />
          <Button
            onClick={() => fileInputRef.current?.click()}
            loading={importing}
            icon={<Icons.uploadFile size={16} />}
          >
            Import SKILL.md
          </Button>
          {!isCreate && (
            <Tooltip title='Delete skill'>
              <button
                type='button'
                onClick={() => setDeleteOpen(true)}
                aria-label='Delete skill'
                className='border-border-strong bg-card text-danger-text hover:border-danger-border inline-flex h-[34px] items-center rounded-button border px-2.5 transition-colors'
              >
                <Icons.trash size={17} />
              </button>
            </Tooltip>
          )}
        </div>
        {skill?.filePath && (
          <div className='text-ink-4 flex items-center gap-2 text-meta'>
            <Icons.page size={14} className='shrink-0' />
            <Mono className='text-ink-3 truncate'>{skill.filePath}</Mono>
          </div>
        )}
      </div>
    </>
  );
}
