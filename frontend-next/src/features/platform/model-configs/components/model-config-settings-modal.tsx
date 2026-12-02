'use client';

import { useEffect } from 'react';
import { useStore } from '@tanstack/react-form';
import { useQuery } from '@tanstack/react-query';
import { Icons } from '@/components/icons';
import { Badge } from '@/components/ui/badge';
import { Alert, AlertDescription } from '@/components/ui/alert';
import { Button } from '@/components/ui/button';
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle
} from '@/components/ui/dialog';
import { Field, FieldDescription, FieldGroup, FieldLabel } from '@/components/ui/field';
import { LoadingButton } from '@/components/ui/loading-button';
import { Skeleton } from '@/components/ui/skeleton';
import { useAppForm } from '@/lib/form';
import { populateFormFromEntity } from '@/lib/form-populate';
import {
  modelConfigQueryOptions,
  providersQueryOptions,
  useModelCapabilities
} from '../api/queries';
import { useTestModelConnection, useUpdateModelConfig } from '../api/mutations';
import {
  modelConfigQuickSettingsSchema,
  type ModelConfigQuickSettingsValues
} from '../schemas/model-config';
import type { LlmModelConfigParams } from '@/types/platform';

/**
 * Quick-settings modal opened from an agent's own editor (`agents/components/agent-form.tsx`'s
 * Configuration card, via a gear icon-button next to the model picker) — deliberately NOT the same
 * component as `model-config-editor-drawer.tsx`'s full create/edit UI, and deliberately a shadcn
 * `Dialog` rather than that file's antd `Modal`, deliberately keeping this one path off
 * antd (the rest of this codebase's model-config editing stays on antd `Modal`, this is the one
 * carve-out). Scope is intentionally narrow: provider is shown read-only (switching providers here
 * would strand the API-key/base-URL fields this modal doesn't show), and there's no fallback-model
 * picker or API-key management — just model name, the two capability-gated generation params, the
 * retry-before-fallback chain, and the existing "Test connection" affordance. Reuses
 * `modelConfigQuickSettingsSchema` (a `.pick()` of the full editor's schema, see that file's header
 * comment) and `useUpdateModelConfig`/`useTestModelConnection` rather than re-deriving either.
 *
 * `supportsTemperature`/`supportsMaxTokens` come from the real `GET /api/v1/model-capabilities`
 * endpoint (`useModelCapabilities`, `../api/queries.ts`) — verified live against the running backend
 * to return exactly `{supportsTemperature, supportsMaxTokens}` for a `provider`/`modelName` pair
 * (`ModelCapabilityService`), matching the contract this modal was speced against with no
 * adaptation needed. A field is simply not rendered when its capability is `false`, and its prior
 * stored value is carried through unchanged on save rather than silently dropped.
 */
export function ModelConfigSettingsModal({
  projectId,
  modelConfigId,
  open,
  onOpenChange
}: {
  projectId: string;
  modelConfigId: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  const { data: existingConfig } = useQuery({
    ...modelConfigQueryOptions(projectId, modelConfigId),
    enabled: open && modelConfigId.length > 0
  });
  const { data: providers } = useQuery({ ...providersQueryOptions(), enabled: open });
  const updateModelConfig = useUpdateModelConfig(projectId, modelConfigId);
  const testConnection = useTestModelConnection();

  const form = useAppForm({
    defaultValues: {
      modelName: '',
      temperature: 0.7,
      maxTokens: 1024,
      maxRetries: 3,
      retryInitialDelayMs: 500,
      retryBackoffMultiplier: 2
    } as ModelConfigQuickSettingsValues,
    validators: { onSubmit: modelConfigQuickSettingsSchema },
    onSubmit: async ({ value }) => {
      if (!existingConfig) return;
      const params: LlmModelConfigParams = {
        ...existingConfig.params,
        temperature:
          capabilities?.supportsTemperature === false
            ? existingConfig.params?.temperature
            : value.temperature,
        maxTokens:
          capabilities?.supportsMaxTokens === false
            ? existingConfig.params?.maxTokens
            : value.maxTokens
      };
      await updateModelConfig.mutateAsync({
        provider: existingConfig.provider,
        modelName: value.modelName,
        params,
        apiKeyId: existingConfig.apiKeyId,
        fallbackModelConfigId: existingConfig.fallbackModelConfigId,
        maxRetries: value.maxRetries,
        retryInitialDelayMs: value.retryInitialDelayMs,
        retryBackoffMultiplier: value.retryBackoffMultiplier
      });
      onOpenChange(false);
    }
  });

  // Re-seed on every fresh load — `populateFormFromEntity` rather than `form.reset(...)`, see that
  // helper's header comment for why the latter silently doesn't re-render this form's fields.
  useEffect(() => {
    if (!existingConfig) return;
    populateFormFromEntity(form, {
      modelName: existingConfig.modelName,
      temperature: existingConfig.params?.temperature ?? 0.7,
      maxTokens: existingConfig.params?.maxTokens ?? 1024,
      maxRetries: existingConfig.maxRetries ?? 3,
      retryInitialDelayMs: existingConfig.retryInitialDelayMs ?? 500,
      retryBackoffMultiplier: existingConfig.retryBackoffMultiplier ?? 2
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [existingConfig]);

  const modelName = useStore(form.store, (s) => s.values.modelName);
  const temperature = useStore(form.store, (s) => s.values.temperature);
  const maxTokens = useStore(form.store, (s) => s.values.maxTokens);

  const { data: capabilities, isFetching: capabilitiesLoading } = useModelCapabilities(
    existingConfig?.provider ?? '',
    modelName
  );

  const providerEntry = providers?.find((p) => p.id === existingConfig?.provider);
  const providerLabel = providerEntry?.label ?? existingConfig?.provider ?? '';

  const testPayload =
    existingConfig && modelName
      ? {
          provider: existingConfig.provider,
          modelName,
          params: { temperature, maxTokens } as LlmModelConfigParams,
          apiKeyId: existingConfig.apiKeyId ?? undefined
        }
      : null;

  async function handleTest() {
    if (!testPayload) return;
    await testConnection.mutateAsync(testPayload);
  }

  const isLoading = modelConfigId.length > 0 && existingConfig === undefined;

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className='sm:max-w-lg'>
        <DialogHeader>
          <DialogTitle>Model settings</DialogTitle>
          <DialogDescription>
            Quick edits for this agent&apos;s bound model config. For provider, API key, or fallback
            model changes, use the full model editor.
          </DialogDescription>
        </DialogHeader>

        {isLoading ? (
          <div className='space-y-3'>
            <Skeleton className='h-9 w-full' />
            <Skeleton className='h-9 w-full' />
            <Skeleton className='h-9 w-full' />
          </div>
        ) : (
          <form
            id='model-config-settings-modal'
            onSubmit={(e) => {
              e.preventDefault();
              form.handleSubmit();
            }}
          >
            <FieldGroup>
              <Field orientation='horizontal'>
                <FieldLabel>Provider</FieldLabel>
                <Badge variant='secondary'>{providerLabel}</Badge>
              </Field>
              <FieldDescription>
                Changing provider isn&apos;t supported from this modal.
              </FieldDescription>

              <form.AppField
                name='modelName'
                children={(field) => <field.TextField label='Model name' required />}
              />

              {capabilities?.supportsTemperature !== false && (
                <form.AppField
                  name='temperature'
                  children={(field) => (
                    <field.TextField label='Temperature' type='number' step={0.1} min={0} max={2} />
                  )}
                />
              )}
              {capabilities?.supportsMaxTokens !== false && (
                <form.AppField
                  name='maxTokens'
                  children={(field) => (
                    <field.TextField label='Max tokens' type='number' step={1} min={1} />
                  )}
                />
              )}

              <div className='space-y-3 rounded-lg border p-3'>
                <FieldLabel>Retry before fallback</FieldLabel>
                <div className='grid grid-cols-3 gap-3'>
                  <form.AppField
                    name='maxRetries'
                    children={(field) => (
                      <field.TextField
                        label='Max retries'
                        type='number'
                        step={1}
                        min={1}
                        max={20}
                      />
                    )}
                  />
                  <form.AppField
                    name='retryInitialDelayMs'
                    children={(field) => (
                      <field.TextField
                        label='Initial delay (ms)'
                        type='number'
                        step={100}
                        min={0}
                        max={60_000}
                      />
                    )}
                  />
                  <form.AppField
                    name='retryBackoffMultiplier'
                    children={(field) => (
                      <field.TextField
                        label='Backoff ×'
                        type='number'
                        step={0.5}
                        min={1}
                        max={10}
                      />
                    )}
                  />
                </div>
              </div>

              <div className='bg-muted/40 flex flex-wrap items-center gap-3 rounded-lg p-3'>
                <Button
                  type='button'
                  variant='outline'
                  size='sm'
                  disabled={!testPayload || testConnection.isPending}
                  onClick={handleTest}
                >
                  {testConnection.isPending ? (
                    <Icons.spinner className='size-4 animate-spin' />
                  ) : null}
                  Test connection
                </Button>
                {testConnection.data ? (
                  testConnection.data.success ? (
                    <Badge
                      variant='outline'
                      className='border-success-border text-success-text'
                    >
                      <Icons.circleCheck className='size-3' />
                      Connected
                      {testConnection.data.latencyMs != null
                        ? ` — ${testConnection.data.latencyMs}ms`
                        : ''}
                    </Badge>
                  ) : (
                    <Alert variant='destructive' className='flex-1'>
                      <AlertDescription>{testConnection.data.message}</AlertDescription>
                    </Alert>
                  )
                ) : (
                  <span className='text-muted-foreground text-xs'>
                    {testPayload ? 'Not tested yet.' : 'No model config context to test yet.'}
                  </span>
                )}
              </div>

              {capabilitiesLoading && (
                <span className='text-muted-foreground text-xs'>Checking model capabilities…</span>
              )}
            </FieldGroup>
          </form>
        )}

        <DialogFooter>
          <Button variant='outline' onClick={() => onOpenChange(false)}>
            Cancel
          </Button>
          <LoadingButton
            type='submit'
            form='model-config-settings-modal'
            loading={updateModelConfig.isPending}
            disabled={isLoading}
          >
            Save changes
          </LoadingButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
