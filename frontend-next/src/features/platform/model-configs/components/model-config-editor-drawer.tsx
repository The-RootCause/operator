'use client';

import { Button, Modal } from 'antd';
import { Icons } from '@/components/icons';
import { LoadingButton } from '@/components/ui/loading-button';
import {
  DIALOG_STYLES,
  ModalFooter,
  ModalTitle
} from '@/features/platform/settings/components/modal-title';
import { AdvancedSection } from './model-config-editor/advanced-section';
import { ApiKeySection } from './model-config-editor/api-key-section';
import { ConnectionTestPanel } from './model-config-editor/connection-test-panel';
import { ModelIdentityFields } from './model-config-editor/model-identity-fields';
import { ProviderField } from './model-config-editor/provider-field';
import { useModelConfigEditor } from './model-config-editor/use-model-config-editor';

/**
 * Model-config editor as a medium (`width={600}`) antd `Modal`. A `Modal`
 * rather than a side sheet, consistent with the rest of the app; sized medium rather than small since this is a denser form with an inline "test connection" result
 * panel and a collapsible advanced-settings section, not a plain few-field form. Route-driven rather
 * than local open-state-driven (unlike `create-project-drawer.tsx`): `models/[modelConfigId]/
 * page.tsx` renders this always-open over the (dimmed) list table, and `modelConfigId === 'new'` is
 * the create case — this mirrors the vendored template's own `/dashboard/product/[productId]` "left
 * in place for direct links" convention, just used as the *primary* entry point here (there's no
 * separate local-state trigger on the list page) since every edit/create already has a real URL
 * worth linking to directly.
 *
 * The provider picker is fed live from `GET /providers` (`providersQueryOptions`) — never a
 * hardcoded list — specifically so a newly backend-enabled provider (Azure OpenAI, added to
 * `ChatModelFactoryImpl` today) shows up as genuinely selectable without a frontend change.
 *
 * State, form and submit flow live in `model-config-editor/use-model-config-editor.ts`; each
 * numbered section below is its own component in `model-config-editor/`.
 */
export function ModelConfigEditorDrawer({
  orgId,
  projectId,
  modelConfigId
}: {
  orgId: string;
  projectId: string;
  modelConfigId: string;
}) {
  const editor = useModelConfigEditor({ orgId, projectId, modelConfigId });
  const { form, isCreate, close, project, isLoading, isSaving, testFailed, testPassed } = editor;

  return (
    <Modal
      styles={DIALOG_STYLES}
      title={
        <ModalTitle
          icon={<Icons.models size={22} />}
          title={isCreate ? 'Add model' : 'Edit model'}
          description={`Available to every environment in ${project?.name ?? 'this project'}.`}
        />
      }
      width={560}
      open
      onCancel={close}
      destroyOnHidden
      loading={isLoading}
      footer={
        <ModalFooter
          hint={
            testFailed
              ? 'You can still save it and fix the key later.'
              : !testPassed
                ? 'You can save without testing and fix the connection later.'
                : undefined
          }
        >
          <Button className='rounded-button' onClick={close}>
            Cancel
          </Button>
          <LoadingButton loading={isSaving} type='submit' form='model-config-editor-drawer'>
            {isCreate ? 'Save model' : 'Save changes'}
          </LoadingButton>
        </ModalFooter>
      }
    >
      <form
        id='model-config-editor-drawer'
        className='flex flex-col gap-3.5'
        onSubmit={(e) => {
          e.preventDefault();
          form.handleSubmit();
        }}
      >
        <ProviderField editor={editor} />
        <ModelIdentityFields editor={editor} />
        <ApiKeySection editor={editor} />
        <AdvancedSection editor={editor} />
        <ConnectionTestPanel editor={editor} />
      </form>
    </Modal>
  );
}
