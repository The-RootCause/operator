import { queryOptions } from '@tanstack/react-query';
import { getObservabilityDestination, getObservabilityDestinations, getObservabilityPresets } from './service';

export const observabilityKeys = {
  all: ['observability'] as const,
  presets: () => [...observabilityKeys.all, 'presets'] as const,
  destinations: (projectId: string) => [...observabilityKeys.all, 'destinations', projectId] as const,
  destination: (projectId: string, id: string) => [...observabilityKeys.destinations(projectId), id] as const
};

export const observabilityPresetsQueryOptions = () =>
  queryOptions({
    queryKey: observabilityKeys.presets(),
    queryFn: getObservabilityPresets,
    // Static server-side catalogue.
    staleTime: 60 * 60 * 1000
  });

export const observabilityDestinationsQueryOptions = (projectId: string) =>
  queryOptions({
    queryKey: observabilityKeys.destinations(projectId),
    queryFn: () => getObservabilityDestinations(projectId)
  });

export const observabilityDestinationQueryOptions = (projectId: string, id: string) =>
  queryOptions({
    queryKey: observabilityKeys.destination(projectId, id),
    queryFn: () => getObservabilityDestination(projectId, id)
  });
