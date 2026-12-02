'use client';

/**
 * Skill editor (`…/skills/new` and `…/skills/[skillId]`) — full page, like the function editor.
 * Header band (tile, name, sync status, pending PR link, import / delete), then:
 *
 * - SKILL.md card: slug (create only — it names `skills/<slug>/`), name, description, allowed tools
 *   (tags, suggesting the environment's tool slugs), extra frontmatter (read-only, sent back as is).
 * - Instructions card: the markdown body, monospace.
 * - References card: `references/*.md` files (add / rename / remove; names must end with .md).
 * - Tool gaps (existing skills): agents that use this skill but lack a tool it names.
 *
 * "Import SKILL.md" reads a local file and posts it to `POST …/skills/validate`; the parsed `skill`
 * replaces the whole form in one step (`importSkill`) and its `errors` land inline. Saving is a git
 * change proposal: `POST` / `PUT …/changes` (base = the loaded `sourceBlobSha`), 202 = a pull request,
 * 409 `STALE_BASE` = the "changed since you opened it" dialog, 400 `INVALID_SKILL` = inline issues.
 *
 * State and handlers live in `skill-editor/use-skill-editor.ts`; each section is its own component
 * in `skill-editor/`.
 */
import { Skeleton } from 'antd';
import { Icons } from '@/components/icons';
import { Callout } from '@/components/platform/ds';
import { getErrorMessage } from '@/lib/platform-api/errors';
import { IssueList } from './skill-editor/issue-list';
import { InstructionsCard, ReferencesCard } from './skill-editor/skill-content-cards';
import { SkillDeleteDialog, SkillStaleDialog } from './skill-editor/skill-editor-dialogs';
import { SkillEditorHeader } from './skill-editor/skill-editor-header';
import { SkillEditorSaveBar } from './skill-editor/skill-editor-save-bar';
import { SkillEditorSidebar } from './skill-editor/skill-editor-sidebar';
import { SkillMdCard } from './skill-editor/skill-md-card';
import { useSkillEditor } from './skill-editor/use-skill-editor';

export function SkillEditorView({
  orgId,
  projectId,
  envId,
  skillId
}: {
  orgId: string;
  projectId: string;
  envId: string;
  skillId: string;
}) {
  const editor = useSkillEditor({ orgId, projectId, envId, skillId });
  const { isCreate, skillQuery, issues } = editor;

  if (!isCreate && skillQuery.isLoading) return <Skeleton active paragraph={{ rows: 10 }} />;
  if (!isCreate && skillQuery.error) {
    return (
      <Callout tone='danger'>
        {getErrorMessage(skillQuery.error, "Couldn't load this skill.")}
      </Callout>
    );
  }

  return (
    <>
      <SkillEditorHeader editor={editor} />

      <div className='grid min-w-0 grid-cols-1 gap-5 xl:grid-cols-[minmax(0,1fr)_360px]'>
        <div className='flex min-w-0 flex-col gap-5'>
          {issues.other.length > 0 && (
            <Callout tone='danger' icon={<Icons.alertCircle size={16} />}>
              <IssueList items={issues.other} />
            </Callout>
          )}

          <SkillMdCard editor={editor} />
          <InstructionsCard editor={editor} />
          <ReferencesCard editor={editor} />
        </div>

        <SkillEditorSidebar editor={editor} />
      </div>

      <SkillEditorSaveBar editor={editor} />
      <SkillStaleDialog editor={editor} />
      <SkillDeleteDialog editor={editor} />
    </>
  );
}
