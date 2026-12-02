'use client';

import * as React from 'react';
import { useRouter } from 'next/navigation';
import { useQuery } from '@tanstack/react-query';
import { toast } from 'sonner';
import { environmentQueryOptions } from '@/features/platform/environments/api/queries';
import { toolsQueryOptions } from '@/features/platform/tools/api/queries';
import { isStaleBaseError } from '@/features/platform/tools/api/service';
import { useIsGitlessProject } from '@/hooks/use-is-gitless-project';
import { getErrorMessage, mutationErrorMessage } from '@/lib/platform-api/errors';
import { useCreateSkill, useDeleteSkill, useSaveSkill } from '../../api/mutations';
import { skillQueryOptions, skillToolGapsQueryOptions } from '../../api/queries';
import { invalidSkillIssues, validateSkill, type SkillIssue } from '../../api/service';
import {
  emptySkillForm,
  formToRequest,
  groupSkillIssues,
  importSkill,
  patchSkillForm,
  requestHash,
  skillToForm,
  validateSkillForm,
  type ReferenceForm,
  type SkillForm
} from '../../lib/skill-form';
import { announceChange, MAX_IMPORT_BYTES, readFileText } from './skill-editor-utils';

/**
 * All of the skill editor's state: the queries it reads, the local `SkillForm` (hydrated during
 * render from the loaded skill), the dirty/issue bookkeeping, and the import / save / discard /
 * load-latest / delete handlers.
 */
export function useSkillEditor({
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
  const isCreate = skillId === 'new';
  const router = useRouter();
  const envBase = `/orgs/${orgId}/projects/${projectId}/env/${envId}`;
  const listHref = `${envBase}/skills`;

  const skillQuery = useQuery({ ...skillQueryOptions(envId, skillId), enabled: !isCreate });
  const skill = skillQuery.data;
  const gapsQuery = useQuery({ ...skillToolGapsQueryOptions(envId, skillId), enabled: !isCreate });
  const { data: environment } = useQuery(environmentQueryOptions(envId));
  const { data: tools } = useQuery(toolsQueryOptions(envId));
  const isPullRequestMode = environment?.writeMode === 'PULL_REQUEST';
  const branchName = environment?.branchName ?? environment?.name ?? 'this branch';
  const isGitless = useIsGitlessProject(projectId) === true;

  const createSkill = useCreateSkill(envId);
  const saveSkill = useSaveSkill(envId, skillId);
  const deleteSkill = useDeleteSkill(envId, skillId);

  const [form, setForm] = React.useState<SkillForm>(emptySkillForm);
  const [baseHash, setBaseHash] = React.useState<string | null>(null);
  const [slugTouched, setSlugTouched] = React.useState(!isCreate);
  const [serverIssues, setServerIssues] = React.useState<SkillIssue[]>([]);
  const [showLocal, setShowLocal] = React.useState(false);
  const [importing, setImporting] = React.useState(false);
  const [staleOpen, setStaleOpen] = React.useState(false);
  const [deleteOpen, setDeleteOpen] = React.useState(false);
  const fileInputRef = React.useRef<HTMLInputElement>(null);

  // Hydrate from the loaded skill (and again after a save refetches it) — adjusted during render
  // against the last-hydrated object rather than in an effect, like the function editor.
  const [hydratedFrom, setHydratedFrom] = React.useState<typeof skill>(undefined);
  if (!isCreate && skill && skill !== hydratedFrom) {
    const next = skillToForm(skill);
    setHydratedFrom(skill);
    setForm(next);
    setBaseHash(requestHash(formToRequest(next)));
  }

  const request = React.useMemo(() => formToRequest(form), [form]);
  const hash = React.useMemo(() => requestHash(request), [request]);
  const isDirty = isCreate || (baseHash !== null && hash !== baseHash);
  const localIssues = React.useMemo(() => validateSkillForm(form, { isCreate }), [form, isCreate]);
  const issues = groupSkillIssues([...(showLocal ? localIssues : []), ...serverIssues]);
  const isSaving = createSkill.isPending || saveSkill.isPending;

  /** Functional update: a patch always applies to the latest form (never a stale copy). */
  const patch = (p: Partial<SkillForm>) => {
    setForm((f) => patchSkillForm(f, p));
    if (serverIssues.length > 0) setServerIssues([]);
  };
  const setReference = (index: number, p: Partial<ReferenceForm>) =>
    setForm((f) => ({
      ...f,
      references: f.references.map((r, j) => (j === index ? { ...r, ...p } : r))
    }));

  // ---- import -----------------------------------------------------------------------------------
  async function onImportFile(file: File | undefined) {
    if (!file) return;
    if (file.size > MAX_IMPORT_BYTES) {
      toast.error('That file is larger than 1 MB — is it really a SKILL.md?');
      return;
    }
    setImporting(true);
    try {
      const document = await readFileText(file);
      const result = await validateSkill(envId, { document });
      if (!result.skill) {
        setServerIssues(
          result.errors.length > 0
            ? result.errors
            : [{ path: '', message: "Couldn't read a skill from that file." }]
        );
        setShowLocal(false);
        toast.error(`Couldn't import ${file.name}`);
        return;
      }
      const imported = result.skill;
      // One object in, one form out — every field from the import at once (§7e).
      setForm((current) => importSkill(current, imported, { keepSlug: !isCreate || slugTouched }));
      setServerIssues(result.errors);
      setShowLocal(false);
      if (!isCreate && imported.slug && imported.slug !== form.slug) {
        toast.info(`Imported into ${form.slug} — the slug of an existing skill can't change.`);
      }
      if (result.errors.length > 0) toast.warning(`Imported ${file.name} with issues — see below.`);
      else toast.success(`Imported ${file.name}`);
    } catch (err) {
      toast.error(getErrorMessage(err, mutationErrorMessage(err, "Couldn't import that file.")));
    } finally {
      setImporting(false);
      if (fileInputRef.current) fileInputRef.current.value = '';
    }
  }

  // ---- save / delete ----------------------------------------------------------------------------
  function onSaveError(err: unknown, fallback: string) {
    const invalid = invalidSkillIssues(err);
    if (invalid) {
      setServerIssues(
        invalid.length > 0 ? invalid : [{ path: '', message: getErrorMessage(err, fallback) }]
      );
      toast.error('The skill has issues — see the highlighted fields.');
    } else if (isStaleBaseError(err)) {
      setStaleOpen(true);
    } else {
      const field = (err as { field?: unknown } | null)?.field;
      const message = getErrorMessage(err, mutationErrorMessage(err, fallback));
      if (typeof field === 'string') setServerIssues([{ path: field, message }]);
      toast.error(message);
    }
  }

  function save() {
    setShowLocal(true);
    if (localIssues.length > 0) {
      toast.error('Fix the highlighted fields first.');
      return;
    }
    setServerIssues([]);
    if (isCreate) {
      createSkill.mutate(request, {
        onSuccess: (result) => {
          announceChange(result, 'Skill created');
          // A pull request isn't served until it merges — the new id doesn't resolve yet.
          const proposed = !!(result?.pendingPrUrl || result?.prNumber);
          router.push(result?.id && !proposed ? `${listHref}/${result.id}` : listHref);
        },
        onError: (err) => onSaveError(err, "Couldn't create the skill. Try again.")
      });
      return;
    }
    saveSkill.mutate(
      { ...request, slug: skill?.slug ?? request.slug, baseCommitSha: skill?.sourceBlobSha ?? '' },
      {
        onSuccess: (result) => {
          announceChange(result, isGitless ? 'Skill saved' : 'Skill committed');
          setShowLocal(false);
          // A PR leaves the served skill unchanged: keep the edits visible but stop calling them dirty.
          if (result?.pendingPrUrl || result?.prNumber) setBaseHash(hash);
        },
        onError: (err) => onSaveError(err, "Couldn't save the skill. Try again.")
      }
    );
  }

  function discard() {
    if (skill) setForm(skillToForm(skill));
    setServerIssues([]);
    setShowLocal(false);
  }

  async function loadLatest() {
    setStaleOpen(false);
    const { data } = await skillQuery.refetch();
    if (data) {
      const next = skillToForm(data);
      setHydratedFrom(data);
      setForm(next);
      setBaseHash(requestHash(formToRequest(next)));
      setServerIssues([]);
    }
  }

  function confirmDelete() {
    deleteSkill.mutate(undefined, {
      onSuccess: (result) => {
        announceChange(result, 'Skill deleted');
        router.push(listHref);
      },
      onError: (err) => {
        setDeleteOpen(false);
        if (isStaleBaseError(err))
          toast.error('This skill changed since it was loaded — reload and try again.');
        else toast.error(mutationErrorMessage(err, "Couldn't delete the skill. Try again."));
      }
    });
  }

  return {
    isCreate,
    envBase,
    listHref,
    skillQuery,
    skill,
    gapsQuery,
    tools,
    isPullRequestMode,
    branchName,
    isGitless,
    deleteSkill,
    form,
    setForm,
    slugTouched,
    setSlugTouched,
    showLocal,
    importing,
    staleOpen,
    setStaleOpen,
    deleteOpen,
    setDeleteOpen,
    fileInputRef,
    isDirty,
    localIssues,
    issues,
    isSaving,
    patch,
    setReference,
    onImportFile,
    save,
    discard,
    loadLatest,
    confirmDelete
  };
}

export type SkillEditor = ReturnType<typeof useSkillEditor>;
