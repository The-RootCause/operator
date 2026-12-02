'use client';

import { Icons } from '@/components/icons';
import { FieldGroup } from '@/components/ui/field';
import { LoadingButton } from '@/components/ui/loading-button';
import { useAppForm } from '@/lib/form';
import { useCreateApiKey } from '../api/mutations';
import { providersQueryOptions } from '../api/queries';
import { createApiKeySchema, type CreateApiKeyFormValues } from '../schemas/api-key';
import { useQuery } from '@tanstack/react-query';
import { Button, Modal } from 'antd';
import { useState } from 'react';
import { toast } from 'sonner';
import { RoleGate } from '@/components/platform/role-gate';
import { mutationErrorMessage } from '@/lib/platform-api/errors';
import { DIALOG_STYLES, ModalFooter, ModalTitle } from '@/features/platform/settings/components/modal-title';

const EMPTY_VALUES: CreateApiKeyFormValues = {
  scope: 'PLATFORM',
  provider: '',
  name: '',
  plaintextValue: '',
  bedrockAccessKeyId: '',
  bedrockSecretAccessKey: '',
  bedrockRegion: ''
};

/**
 * Small (`width={480}`) "add API key" `Modal`. Scope (PLATFORM/PROVIDER) + provider
 * picker + name/value fields; the provider picker is populated from the live
 * `GET /api/v1/providers` catalog (see `../api/service.ts`'s header comment for why this doesn't
 * reuse a hard-coded `PROVIDERS` list). A `Modal` rather than a side sheet, consistent with the
 * rest of the app. Unlike `create-webhook-drawer.tsx`, this one does NOT reveal a one-time secret
 * after creation — it toasts and closes immediately on success.
 *
 * `BEDROCK` is the one provider (id verified against `Provider.java`/`GET /providers`) whose
 * stored credential isn't a single opaque string — `ChatModelFactoryImpl.parseBedrockCredentials`
 * expects `api_keys.value` to decrypt to a JSON object `{accessKeyId, secretAccessKey, region}`.
 * Rather than make the user hand-construct that JSON in the single generic "Value" field, three
 * real fields (Access Key ID / Secret Access Key / Region, see `schemas/api-key.ts`) render in its
 * place when `provider === 'BEDROCK'`, and get JSON.stringify'd into that exact shape right before
 * `plaintextValue` is submitted — the `POST /orgs/{orgId}/api-keys` contract itself never changes.
 */
function CreateApiKeyDrawer({ orgId, open, onOpenChange }: { orgId: string; open: boolean; onOpenChange: (open: boolean) => void }) {
  const createApiKey = useCreateApiKey(orgId);
  const { data: providers } = useQuery({ ...providersQueryOptions(), enabled: open });

  const form = useAppForm({
    defaultValues: EMPTY_VALUES,
    validators: { onSubmit: createApiKeySchema },
    onSubmit: async ({ value }) => {
      const isBedrock = value.scope === 'PROVIDER' && value.provider === 'BEDROCK';
      // Backend contract is unchanged (`POST /orgs/{orgId}/api-keys` still takes a single opaque
      // `plaintextValue` string) — for Bedrock the three sub-fields are assembled into the exact
      // JSON shape `ChatModelFactoryImpl.parseBedrockCredentials` expects client-side, right here.
      const plaintextValue = isBedrock
        ? JSON.stringify({
            accessKeyId: value.bedrockAccessKeyId,
            secretAccessKey: value.bedrockSecretAccessKey,
            region: value.bedrockRegion
          })
        : (value.plaintextValue ?? '');
      await createApiKey.mutateAsync(
        {
          scope: value.scope,
          provider: value.scope === 'PROVIDER' ? (value.provider ?? null) : null,
          name: value.name,
          plaintextValue
        },
        {
          onSuccess: () => {
            toast.success(`API key "${value.name}" created`);
            onOpenChange(false);
            form.reset();
          },
          onError: (err) => toast.error(mutationErrorMessage(err, "Couldn't create API key. Try again."))
        }
      );
    }
  });

  return (
    <Modal
      styles={DIALOG_STYLES}
      title={
        <ModalTitle
          icon={<Icons.apiKeys size={22} />}
          title='Add API key'
          description='Stored encrypted on the organization and never shown again.'
        />
      }
      width={480}
      open={open}
      onCancel={() => onOpenChange(false)}
      destroyOnHidden
      footer={
        <ModalFooter>
          <Button onClick={() => onOpenChange(false)}>Cancel</Button>
          <LoadingButton loading={createApiKey.isPending} type='submit' form='create-api-key-drawer'>
            Add key
          </LoadingButton>
        </ModalFooter>
      }
    >
      <form
        id='create-api-key-drawer'
        className='space-y-6'
        onSubmit={(e) => {
          e.preventDefault();
          form.handleSubmit();
        }}
      >
        <FieldGroup>
          <form.AppField
            name='scope'
            children={(field) => (
              <field.SelectField
                label='Scope'
                required
                options={[
                  { value: 'PLATFORM', label: 'Platform' },
                  { value: 'PROVIDER', label: 'Provider' }
                ]}
              />
            )}
          />

          <form.Subscribe selector={(state) => state.values.scope}>
            {(scope) =>
              scope === 'PROVIDER' && (
                <form.AppField
                  name='provider'
                  listeners={{
                    // Fields belonging to the *previous* provider stop meaning anything once the
                    // provider changes — same discipline as `model-config-editor-drawer.tsx`'s
                    // provider field listener. Without this, switching to Bedrock and back (without
                    // closing the Modal) would leave stale values sitting in the about-to-be-hidden
                    // fields, and switching *into* Bedrock after typing a generic "Value" would leave
                    // that stale plaintext value around too.
                    onChange: ({ fieldApi }) => {
                      fieldApi.form.setFieldValue('plaintextValue', '');
                      fieldApi.form.setFieldValue('bedrockAccessKeyId', '');
                      fieldApi.form.setFieldValue('bedrockSecretAccessKey', '');
                      fieldApi.form.setFieldValue('bedrockRegion', '');
                    }
                  }}
                  children={(field) => (
                    <field.SelectField
                      label='Provider'
                      required
                      placeholder='Select a provider'
                      options={(providers ?? [])
                        .filter((p) => !p.comingSoon)
                        .map((p) => ({ value: p.id, label: p.label }))}
                    />
                  )}
                />
              )
            }
          </form.Subscribe>

          <form.AppField
            name='name'
            children={(field) => <field.TextField label='Name' required placeholder='Production OpenAI key' />}
          />

          <form.Subscribe selector={(state) => [state.values.scope, state.values.provider] as const}>
            {([scope, provider]) =>
              scope === 'PROVIDER' && provider === 'BEDROCK' ? (
                <>
                  <form.AppField
                    name='bedrockAccessKeyId'
                    children={(field) => <field.TextField label='Access Key ID' required autoComplete='off' placeholder='AKIA…' />}
                  />
                  <form.AppField
                    name='bedrockSecretAccessKey'
                    children={(field) => (
                      <field.TextField label='Secret Access Key' required type='password' autoComplete='off' placeholder='wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY' />
                    )}
                  />
                  <form.AppField
                    name='bedrockRegion'
                    children={(field) => <field.TextField label='Region' required autoComplete='off' placeholder='us-east-1' />}
                  />
                </>
              ) : (
                <form.AppField
                  name='plaintextValue'
                  children={(field) => <field.TextField label='Value' required type='password' autoComplete='off' placeholder='sk-…' />}
                />
              )
            }
          </form.Subscribe>
        </FieldGroup>
      </form>
    </Modal>
  );
}

export function CreateApiKeyDrawerTrigger({ orgId }: { orgId: string }) {
  const [open, setOpen] = useState(false);
  // `CreateApiKeyDrawer` (and the `useAppForm` state living inside it) is always mounted in this
  // tree -- only the antd `Modal`'s portal content unmounts/remounts via `destroyOnHidden` when
  // `open` toggles, NOT the React component that owns the form hook. Without this key, values typed
  // on a previous open silently survive in TanStack Form's internal state and reappear pre-filled
  // next time "Add API key" is opened -- same bug, same fix as `github-app-config-view.tsx`'s
  // `GithubAppConfigModal` (`modalKey`, see that file's header comment): bump the key on every open
  // to force a genuine remount (fresh `useAppForm` instance) instead of relying on `destroyOnHidden`,
  // which only handles the visual open/close transition.
  const [drawerKey, setDrawerKey] = useState(0);

  function openDrawer() {
    setDrawerKey((k) => k + 1);
    setOpen(true);
  }

  return (
    <>
      {/* ADMIN-only on the backend (infra/CLAUDE.md "Org authorization"): disabled with the reason for members. */}
      <RoleGate>
        <Button type='primary' className='rounded-button' icon={<Icons.add size={17} />} onClick={openDrawer}>
          Add API key
        </Button>
      </RoleGate>
      <CreateApiKeyDrawer key={drawerKey} orgId={orgId} open={open} onOpenChange={setOpen} />
    </>
  );
}
