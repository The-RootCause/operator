'use client';

import { Icons } from '@/components/icons';
import { DIALOG_STYLES, ModalTitle } from '@/features/platform/settings/components/modal-title';
import { FieldGroup } from '@/components/ui/field';
import { useAppForm } from '@/lib/form';
import { populateFormFromEntity } from '@/lib/form-populate';
import { useUpdateKbSource } from '../api/mutations';
import { KB_EDITABLE_SOURCE_TYPES, KB_SOURCE_TYPE_HELP, kbSourceFormSchema, type KbSourceFormValues } from '../schemas/kb-source';
import { getErrorMessage, getFieldError } from '@/lib/platform-api/errors';
import { useStore } from '@tanstack/react-form';
import { Modal } from 'antd';
import * as React from 'react';
import { toast } from 'sonner';
import type { KbSourceView } from '@/types/platform';

const SOURCE_TYPE_OPTIONS = KB_EDITABLE_SOURCE_TYPES.map((value) => ({ value, label: value }));

/** Only GIT_FILE/URL sources are editable (the table hides Edit for uploads); coerce defensively. */
function editableValues(source: KbSourceView): KbSourceFormValues {
  return { sourceType: source.sourceType === 'URL' ? 'URL' : 'GIT_FILE', uri: source.uri };
}

/**
 * Edit-only source modal. Adding sources goes through `kb-add-content-modal.tsx` (Import / Paste
 * bulk URLs) — this component only handles editing a source that already exists (fixing a typo'd
 * URL, correcting its type), a bounded single-entity edit that fits a Modal, not a Drawer.
 */
function KbSourceEditModal({
  envId,
  kbId,
  source,
  onClose
}: {
  envId: string;
  kbId: string;
  source: KbSourceView;
  onClose: () => void;
}) {
  const updateSource = useUpdateKbSource(envId, kbId);

  const form = useAppForm({
    defaultValues: editableValues(source),
    validators: { onSubmit: kbSourceFormSchema },
    onSubmit: async ({ value }) => {
      try {
        await updateSource.mutateAsync({ sourceId: source.id, input: value });
        toast.success('Source updated');
        onClose();
      } catch (error) {
        // A blocked/invalid URL or repo path comes back as a 400 `{field: 'uri', message}` — show
        // it under the input rather than a generic toast.
        const fieldError = getFieldError(error);
        if (fieldError && (fieldError.field === 'uri' || fieldError.field === 'sourceType')) {
          form.setFieldMeta(fieldError.field, (meta) => ({
            ...meta,
            isTouched: true,
            errorMap: { ...meta?.errorMap, onSubmit: [{ message: fieldError.message }] }
          }));
          return;
        }
        toast.error(getErrorMessage(error, "Couldn't update source. Try again."));
      }
    }
  });

  React.useEffect(() => {
    populateFormFromEntity(form, editableValues(source));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [source]);

  const sourceType = useStore(form.store, (s) => s.values.sourceType);

  return (
    <Modal
      styles={DIALOG_STYLES}
      title={<ModalTitle icon={<Icons.link size={22} />} title='Edit source' description='Changes apply on the next reindex.' />}
      open
      onCancel={onClose}
      onOk={() => form.handleSubmit()}
      confirmLoading={updateSource.isPending}
      okText='Save changes'
      destroyOnHidden
      width={480}
    >
      <form
        id='kb-source-edit-modal'
        className='space-y-6'
        onSubmit={(e) => {
          e.preventDefault();
          form.handleSubmit();
        }}
      >
        <FieldGroup>
          <form.AppField name='sourceType' children={(field) => <field.SelectField label='Type' required options={SOURCE_TYPE_OPTIONS} />} />
          <form.AppField
            name='uri'
            children={(field) => (
              <field.TextField
                label={sourceType === 'URL' ? 'URL' : 'File path'}
                required
                placeholder={sourceType === 'URL' ? 'https://example.com/handbook' : 'docs/handbook.md'}
                description={KB_SOURCE_TYPE_HELP[sourceType]}
              />
            )}
          />
        </FieldGroup>
      </form>
    </Modal>
  );
}

export function useKbSourceEditModal({ envId, kbId }: { envId: string; kbId: string }) {
  const [editing, setEditing] = React.useState<KbSourceView | null>(null);

  return {
    openEdit: (source: KbSourceView) => setEditing(source),
    modal: editing && (
      <KbSourceEditModal envId={envId} kbId={kbId} source={editing} key={editing.id} onClose={() => setEditing(null)} />
    )
  };
}
