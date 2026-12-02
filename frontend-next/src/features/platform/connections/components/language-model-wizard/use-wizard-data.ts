import { providerName } from '@/components/icons/provider-tile';
import { agentsQueryOptions } from '@/features/platform/agents/api/queries';
import { useDeleteModelConnection } from '@/features/platform/connections/api/mutations';
import {
  connectionCatalogQueryOptions,
  connectionsQueryOptions,
  modelConfigOptionsQueryOptions,
  modelConnectionQueryOptions,
  providerSchemaQueryOptions,
  secretOptionsQueryOptions
} from '@/features/platform/connections/api/queries';
import { fallbackProviderFields } from '@/features/platform/connections/provider-fields';
import { environmentsQueryOptions } from '@/features/platform/environments/api/queries';
import { useQuery } from '@tanstack/react-query';
import * as React from 'react';
import type { ConnectionWizardProps } from '../wizard-props';
import { fallbackOptions } from './models-step';

/** The wizard's lookups (environments, secrets, catalog, schema, model configs, saved connection). */
export function useLanguageModelWizardData({
  projectId,
  provider,
  connectionId
}: Pick<ConnectionWizardProps, 'projectId' | 'provider' | 'connectionId'>) {
  const manage = !!connectionId;

  const envQ = useQuery(environmentsQueryOptions(projectId));
  const secretsQ = useQuery(secretOptionsQueryOptions(projectId));
  const catalogQ = useQuery(connectionCatalogQueryOptions(projectId, 'LANGUAGE_MODEL'));
  const connectionsQ = useQuery(connectionsQueryOptions(projectId, 'LANGUAGE_MODEL'));
  const schemaQ = useQuery(providerSchemaQueryOptions(projectId, 'LANGUAGE_MODEL', provider));
  const configsQ = useQuery(modelConfigOptionsQueryOptions(projectId));
  // Declared before the detail query so a finished delete turns it off (no refetch of a 404).
  const deleteM = useDeleteModelConnection();
  const detailQ = useQuery({
    ...modelConnectionQueryOptions(connectionId ?? ''),
    enabled: manage && !deleteM.isSuccess
  });

  const environments = React.useMemo(() => envQ.data ?? [], [envQ.data]);
  const envIds = React.useMemo(() => environments.map((e) => e.id), [environments]);
  const secrets = React.useMemo(() => secretsQ.data ?? [], [secretsQ.data]);
  const defaultEnv = environments.find((e) => e.isDefault) ?? environments[0];
  const agentsQ = useQuery({
    ...agentsQueryOptions(defaultEnv?.id ?? ''),
    enabled: !!defaultEnv?.mainAgentId
  });
  const mainAgent = agentsQ.data?.find((a) => a.id === defaultEnv?.mainAgentId) ?? null;

  const catalogEntry = catalogQ.data?.find((c) => c.provider === provider);
  // Provider field schema (real: `GET …/model-connections/catalog/{provider}/fields`); the local
  // fallback only covers a failed/slow lookup.
  const schema = React.useMemo(() => {
    const s = schemaQ.data ?? fallbackProviderFields('LANGUAGE_MODEL', provider);
    return {
      needsKey: s.needsKey,
      keyRequired: s.keyRequired ?? s.needsKey,
      keyLabel: s.keyLabel || 'API key',
      keyHelp: s.keyHelp ?? null,
      suggestedSecretName: s.suggestedSecretName,
      fields: s.fields?.length ? s.fields : (catalogEntry?.fields ?? [])
    };
  }, [schemaQ.data, catalogEntry, provider]);
  const name = catalogEntry?.name ?? providerName(provider);
  const fallbacks = React.useMemo(
    () => fallbackOptions(configsQ.data ?? [], provider, connectionId ?? null),
    [configsQ.data, provider, connectionId]
  );
  // Project defaults already held by ANOTHER connection: a new connection then starts without that
  // role, so saving it never silently takes the default away. The user can still pick
  // "Make default" in the Models step, which is an explicit choice.
  const otherConfigs = React.useMemo(
    () => (configsQ.data ?? []).filter((o) => !connectionId || o.connectionId !== connectionId),
    [configsQ.data, connectionId]
  );
  const existingDefaults = React.useMemo(
    () => ({
      chat: otherConfigs.some((o) => o.role === 'DEFAULT_CHAT'),
      embedding: otherConfigs.some((o) => o.role === 'DEFAULT_EMBEDDING')
    }),
    [otherConfigs]
  );

  return {
    envQ,
    secretsQ,
    catalogQ,
    connectionsQ,
    schemaQ,
    configsQ,
    deleteM,
    detailQ,
    environments,
    envIds,
    secrets,
    defaultEnv,
    agentsQ,
    mainAgent,
    schema,
    name,
    fallbacks,
    otherConfigs,
    existingDefaults
  };
}
