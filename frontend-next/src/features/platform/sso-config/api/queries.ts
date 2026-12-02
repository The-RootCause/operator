import { queryOptions } from "@tanstack/react-query";
import { getSsoConfig } from "./service";

export const ssoConfigKeys = {
  all: ["sso-config"] as const,
  detail: (orgId: string) => [...ssoConfigKeys.all, "detail", orgId] as const,
};

export const ssoConfigQueryOptions = (orgId: string) =>
  queryOptions({
    queryKey: ssoConfigKeys.detail(orgId),
    queryFn: () => getSsoConfig(orgId),
  });
