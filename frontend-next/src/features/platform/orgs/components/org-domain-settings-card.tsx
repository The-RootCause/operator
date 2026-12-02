'use client';

import { FieldGroup } from '@/components/ui/field';
import { useAppForm } from '@/lib/form';
import { useUpdateOrganizationDomain } from '../api/mutations';
import { getUpdateOrganizationErrorMessage } from '../api/service';
import { buildOrgDomainPayload, orgDomainFormSchema, type OrgDomainFormValues } from '../schemas/org-domain';
import { Button, Card, Typography } from 'antd';
import * as React from 'react';
import { toast } from 'sonner';
import type { Organization } from '@/types/platform';

const { Text, Title } = Typography;

/**
 * Self-service editing of the org's `domain` after creation, so a typo'd/missing domain doesn't
 * permanently lock an org out of email-domain auto-join (`POST /orgs/auto-join`). One field, one
 * save button — deliberately not a general org-settings form. Lives on the Settings page (`features/platform/settings/components/
 * settings-view.tsx`), rendered above the API Keys/SSO/GitHub App/Audit Log tabs since the domain
 * isn't really a fit for any one of those four, rather than as a fifth tab.
 */
export function OrgDomainSettingsCard({ orgId, organization }: { orgId: string; organization: Organization }) {
  const updateDomain = useUpdateOrganizationDomain(orgId);

  const form = useAppForm({
    defaultValues: { domain: organization.domain ?? '' } satisfies OrgDomainFormValues,
    validators: { onSubmit: orgDomainFormSchema },
    onSubmit: async ({ value }) => {
      await updateDomain.mutateAsync(buildOrgDomainPayload(value), {
        onSuccess: () => toast.success('Organization domain saved'),
        onError: (error) =>
          toast.error(getUpdateOrganizationErrorMessage(error) ?? "Couldn't save the organization domain. Try again.")
      });
    }
  });

  return (
    <Card>
      <Title level={5} style={{ margin: 0 }}>
        Organization domain
      </Title>
      <Text type='secondary'>
        Used for email-domain auto-join on first login — a new user whose email matches this domain
        joins this org automatically. Leave blank to disable auto-join for this org.
      </Text>
      <form
        id='org-domain-form'
        style={{ marginTop: 12 }}
        onSubmit={(e) => {
          e.preventDefault();
          form.handleSubmit();
        }}
      >
        <FieldGroup>
          <form.AppField
            name='domain'
            children={(field) => <field.TextField label='Domain' placeholder='acme.com' />}
          />
          <div>
            <Button type='primary' htmlType='submit' form='org-domain-form' loading={updateDomain.isPending}>
              Save
            </Button>
          </div>
        </FieldGroup>
      </form>
    </Card>
  );
}
