'use client';

import { Input } from 'antd';
import { Icons } from '@/components/icons';
import { Mono } from '@/components/platform/ds';
import { PanelCard } from '@/features/platform/agents/components/list-primitives';
import { refUid } from '../../lib/skill-form';
import { IssueList } from './issue-list';
import type { SkillEditor } from './use-skill-editor';

/** Instructions card: the markdown body, monospace. */
export function InstructionsCard({ editor }: { editor: SkillEditor }) {
  const { form, issues, patch } = editor;
  return (
    <PanelCard title='Instructions' bodyClassName='flex flex-col gap-2'>
      <Input.TextArea
        value={form.body}
        onChange={(e) => patch({ body: e.target.value })}
        autoSize={{ minRows: 16, maxRows: 60 }}
        spellCheck={false}
        placeholder={'# Refunds\n\n1. Look up the order first.\n2. …'}
        status={issues.fields.body ? 'error' : undefined}
        className='font-mono text-xs leading-relaxed'
        aria-label='Skill instructions (markdown)'
      />
      <IssueList items={issues.fields.body} />
      <span className='text-ink-4 text-caption'>
        Markdown — the body of <Mono>skills/{form.slug || '<slug>'}/SKILL.md</Mono> after its
        frontmatter. Point to a reference by its file name, e.g.{' '}
        <Mono>references/edge-cases.md</Mono>.
      </span>
    </PanelCard>
  );
}

/** References card: `references/*.md` files (add / rename / remove; names must end with .md). */
export function ReferencesCard({ editor }: { editor: SkillEditor }) {
  const { form, setForm, issues, setReference } = editor;
  return (
    <PanelCard
      title='References'
      action={
        <button
          type='button'
          onClick={() =>
            setForm((f) => ({
              ...f,
              references: [...f.references, { uid: refUid(), name: '', content: '' }]
            }))
          }
          className='text-primary hover:text-primary-hover inline-flex items-center gap-1 font-medium'
        >
          <Icons.add size={15} /> Add reference
        </button>
      }
      bodyClassName='flex flex-col gap-3'
    >
      {form.references.length === 0 ? (
        <span className='text-ink-4 text-meta'>
          No references. Longer material the skill reads only when needed goes here, one markdown
          file each.
        </span>
      ) : (
        form.references.map((r, i) => (
          <div
            key={r.uid}
            className='border-border flex min-w-0 flex-col gap-2 rounded-input border p-2.5'
          >
            <div className='flex items-center gap-2'>
              <span className='text-ink-4 font-mono text-xs'>references/</span>
              <Input
                value={r.name}
                onChange={(e) => setReference(i, { name: e.target.value })}
                placeholder='edge-cases.md'
                aria-label={`Reference ${i + 1} file name`}
                status={issues.references[i] ? 'error' : undefined}
                className='min-w-0 flex-1 font-mono text-xs'
              />
              <button
                type='button'
                aria-label={`Remove reference ${i + 1}`}
                onClick={() =>
                  setForm((f) => ({
                    ...f,
                    references: f.references.filter((x) => x.uid !== r.uid)
                  }))
                }
                className='text-ink-4 hover:text-danger-text hover:bg-hover-wash rounded-nav flex size-8 shrink-0 items-center justify-center'
              >
                <Icons.close size={16} />
              </button>
            </div>
            <IssueList items={issues.references[i]} />
            <Input.TextArea
              value={r.content}
              onChange={(e) => setReference(i, { content: e.target.value })}
              autoSize={{ minRows: 4, maxRows: 24 }}
              spellCheck={false}
              placeholder='Markdown content'
              aria-label={`Reference ${i + 1} content`}
              className='font-mono text-xs leading-relaxed'
            />
          </div>
        ))
      )}
      <IssueList items={issues.referencesGeneral} />
    </PanelCard>
  );
}
