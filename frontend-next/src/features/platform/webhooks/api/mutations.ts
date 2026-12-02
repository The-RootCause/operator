'use client';

import { useMutation, useQueryClient } from '@tanstack/react-query';
import {
  createWebhook,
  deleteWebhook,
  rotateWebhookSecret,
  updateWebhook,
  type CreateWebhookInput,
  type UpdateWebhookInput
} from './service';
import { webhookKeys } from './queries';

export function useCreateWebhook(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: CreateWebhookInput) => createWebhook(envId, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: webhookKeys.list(envId) });
    }
  });
}

export function useUpdateWebhook(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ id, input }: { id: string; input: UpdateWebhookInput }) =>
      updateWebhook(envId, id, input),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: webhookKeys.list(envId) });
    }
  });
}

export function useRotateWebhookSecret(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (id: string) => rotateWebhookSecret(envId, id),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: webhookKeys.list(envId) });
    }
  });
}

export function useDeleteWebhook(envId: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (id: string) => deleteWebhook(envId, id),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: webhookKeys.list(envId) });
    }
  });
}
