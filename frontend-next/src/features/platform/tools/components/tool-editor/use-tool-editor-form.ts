'use client';

import { useAppForm } from '@/lib/form';
import { useRouter } from 'next/navigation';
import { useStore } from '@tanstack/react-form';
import * as React from 'react';
import { toast } from 'sonner';
import type { StaleSaveConflict } from '@/components/platform/stale-save-dialog';
import type { Tool } from '@/types/platform';
import { useCreateTool, useSaveTool } from '../../api/mutations';
import { isStaleBaseError } from '../../api/service';
import { EMPTY_TOOL_FORM_VALUES, toolFormSchema, type ToolFormValues } from '../../schemas/tool';
import {
  paramRowsToSchema,
  schemaToParamRows,
  toolPassthroughBinding,
  toolSavePayload,
  toolToFormValues
} from './tool-editor-utils';

export type StaleBaseInfo = StaleSaveConflict & { mine: Record<string, unknown> };

/**
 * The tool editor's ONE TanStack form (shared by every tab — unmounting a tab's fields keeps their
 * values in the form store), its hydration from the loaded tool, and the create/save submit flow
 * (git-backed change proposal via `useSaveTool`/`useCreateTool`, with the stale-base 409 captured
 * into `staleBaseInfo` for the Refresh dialog).
 */
export function useToolEditorForm({
  envId,
  toolId,
  isCreate,
  tool,
  isPullRequestMode,
  toolsListHref,
  onMissingName
}: {
  envId: string;
  toolId: string;
  isCreate: boolean;
  tool: Tool | undefined;
  isPullRequestMode: boolean;
  toolsListHref: string;
  /** Create-only: called when submit is blocked by a blank name (the view jumps to Overview). */
  onMissingName: () => void;
}) {
  const router = useRouter();
  const createTool = useCreateTool(envId);
  const saveTool = useSaveTool(envId, toolId);

  const [staleBaseInfo, setStaleBaseInfo] = React.useState<StaleBaseInfo | null>(null);

  // Raw passthrough for kinds with no dedicated implementationBinding UI (see
  // `buildImplementationBinding`) — kept out of the form itself since there's nothing to edit.
  const [passthroughBinding, setPassthroughBinding] = React.useState<
    Record<string, unknown> | undefined
  >(undefined);
  // The values the form was hydrated from — the dirty bar compares against this, Discard restores it.
  const [snapshot, setSnapshot] = React.useState<ToolFormValues>(EMPTY_TOOL_FORM_VALUES);

  const form = useAppForm({
    defaultValues: EMPTY_TOOL_FORM_VALUES,
    validators: { onSubmit: toolFormSchema },
    onSubmitInvalid: () =>
      toast.error('Some fields need attention — check the Details and Request tabs.'),
    onSubmit: async ({ value }) => {
      const payload = toolSavePayload(value, passthroughBinding);
      const { jsonSchema, implementationBinding, paramBindings, triggerGuidance } = payload;

      if (isCreate) {
        // Create-only "name is required" — the shared zod schema doesn't enforce it (the edit form
        // never mounts this field).
        if (!value.name.trim()) {
          toast.error('Name is required');
          onMissingName();
          return;
        }
        await createTool.mutateAsync(
          {
            name: value.name,
            description: value.description,
            kind: value.kind,
            jsonSchema,
            implementationBinding,
            paramBindings,
            triggerGuidance
          },
          {
            onSuccess: (result) => {
              toast.success(isPullRequestMode ? 'Tool proposed in a pull request' : 'Tool created');
              router.push(result.id ? `${toolsListHref}/${result.id}` : toolsListHref);
            },
            onError: () => toast.error("Couldn't create tool. Try again.")
          }
        );
        return;
      }

      if (!tool) return;
      await saveTool.mutateAsync(
        {
          ...payload,
          // See SaveToolInput.baseCommitSha's own doc comment — compared against the git file's
          // blob sha server-side, not its commit sha.
          baseCommitSha: tool.sourceBlobSha
        },
        {
          onSuccess: () =>
            toast.success(isPullRequestMode ? 'Change proposed in a pull request' : 'Tool saved'),
          onError: (err) => {
            if (isStaleBaseError(err)) {
              setStaleBaseInfo({
                currentHeadSha: err.currentHeadSha,
                yourBaseSha: err.yourBaseSha,
                mine: payload
              });
            } else {
              toast.error("Couldn't save tool. Try again.");
            }
          }
        }
      );
    }
  });

  function applyValues(next: ToolFormValues) {
    // `form.reset(next)` updates `form.state.values` but the REACTIVE store every `useStore` read
    // subscribes to never re-renders off it (real bug: every field stayed blank after loading a
    // saved tool) — setting each top-level key through `setFieldValue` does.
    (Object.keys(next) as Array<keyof ToolFormValues>).forEach((key) => {
      form.setFieldValue(key, next[key]);
    });
  }

  React.useEffect(() => {
    if (isCreate || !tool) return;
    setPassthroughBinding(toolPassthroughBinding(tool));
    const nextValues = toolToFormValues(tool);
    setSnapshot(nextValues);
    applyValues(nextValues);
    // form is stable across renders (from useAppForm) — only re-sync when the loaded tool changes.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [tool, isCreate]);

  const values = useStore(form.store, (s) => s.values);

  function toggleAdvanced(next: boolean) {
    if (next) {
      // Entering advanced mode: the raw textarea reflects the structured builder's current state.
      form.setFieldValue(
        'jsonSchemaText',
        JSON.stringify(paramRowsToSchema(values.params), null, 2)
      );
    } else {
      // Leaving advanced mode: re-derive the structured rows from whatever the user hand-edited.
      try {
        const parsed = JSON.parse(values.jsonSchemaText) as Record<string, unknown>;
        form.setFieldValue('params', schemaToParamRows(parsed));
      } catch {
        toast.error('Fix the JSON Schema before leaving advanced mode — it must be valid JSON.');
        return;
      }
    }
    form.setFieldValue('useAdvancedSchema', next);
  }

  function formatJsonBody() {
    try {
      form.setFieldValue('httpBody', JSON.stringify(JSON.parse(values.httpBody), null, 2));
    } catch {
      toast.error('Body is not valid JSON — fix it before formatting.');
    }
  }

  return {
    form,
    values,
    snapshot,
    passthroughBinding,
    applyValues,
    staleBaseInfo,
    setStaleBaseInfo,
    toggleAdvanced,
    formatJsonBody,
    isPending: isCreate ? createTool.isPending : saveTool.isPending
  };
}

/** The editor's form instance, for section components that render its fields. */
export type ToolEditorForm = ReturnType<typeof useToolEditorForm>['form'];
