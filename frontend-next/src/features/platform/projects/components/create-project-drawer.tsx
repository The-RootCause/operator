'use client';

import { Icons } from '@/components/icons';
import { FieldGroup } from '@/components/ui/field';
import { useAppForm } from '@/lib/form';
import { getErrorMessage, getFieldError } from '@/lib/platform-api/errors';
import { useCreateProject } from '../api/mutations';
import { slugify } from '../lib/slugify';
import { createProjectSchema, type CreateProjectFormValues } from '../schemas/project';
import { Button, Modal } from 'antd';
import { useRef, useState } from 'react';
import { toast } from 'sonner';
import { RoleGate } from '@/components/platform/role-gate';

/**
 * Small (`width={480}`) create-project `Modal` with name and slug fields, and the
 * "mocked until the GitHub App integration lands" framing for what a created project actually
 * provisions. A `Modal` rather than a side sheet, consistent with the rest of the app.
 */
export function CreateProjectDrawer({ orgId, open, onOpenChange }: { orgId: string; open: boolean; onOpenChange: (open: boolean) => void }) {
  const createProject = useCreateProject(orgId);
  // The slug the name last generated. While the slug field still equals it, the user hasn't
  // touched the slug, so typing in Name keeps regenerating it (same "until the user edits it"
  // behavior as the New environment dialog's branch field).
  const autoSlug = useRef('');

  const form = useAppForm({
    defaultValues: { name: '', slug: '' } as CreateProjectFormValues,
    validators: { onSubmit: createProjectSchema },
    onSubmit: async ({ value }) => {
      try {
        await createProject.mutateAsync({ name: value.name.trim(), slug: value.slug.trim() });
      } catch (error) {
        // A 409 duplicate slug / 400 invalid field comes back as `{field, message}` — show it
        // under the input instead of a generic toast. Caught here (not left to `mutateAsync`'s
        // own rejection) so it never becomes an unhandled promise rejection.
        const fieldError = getFieldError(error);
        if (fieldError && (fieldError.field === 'slug' || fieldError.field === 'name')) {
          form.setFieldMeta(fieldError.field, (meta) => ({
            ...meta,
            isTouched: true,
            errorMap: { ...meta?.errorMap, onSubmit: [{ message: fieldError.message }] }
          }));
          return;
        }
        toast.error(getErrorMessage(error, "Couldn't create project. Try again."));
        return;
      }
      toast.success('Project created');
      onOpenChange(false);
      autoSlug.current = '';
      form.reset();
    }
  });

  return (
    <Modal
      title='New project'
      width={480}
      open={open}
      onCancel={() => onOpenChange(false)}
      destroyOnHidden
      footer={
        <div className='flex justify-end gap-2'>
          <Button onClick={() => onOpenChange(false)}>Cancel</Button>
          <Button type='primary' htmlType='submit' form='create-project-drawer' loading={createProject.isPending}>
            Create project
          </Button>
        </div>
      }
    >
      <p className='text-muted-foreground mb-4 text-sm'>
        Creates the project with a <code>main</code> environment. Changes use built-in versioning;
        you can store the project in a GitHub repository later from Settings → GitHub.
      </p>
      <form
        id='create-project-drawer'
        className='space-y-6'
        onSubmit={(e) => {
          e.preventDefault();
          form.handleSubmit();
        }}
      >
        <FieldGroup>
          <form.AppField
            name='name'
            listeners={{
              onChange: ({ value }) => {
                if (form.getFieldValue('slug') !== autoSlug.current) return;
                autoSlug.current = slugify(value);
                form.setFieldValue('slug', autoSlug.current);
              }
            }}
            children={(field) => <field.TextField label='Name' required placeholder='Support Bot' />}
          />
          <form.AppField
            name='slug'
            children={(field) => (
              <field.TextField
                label='Slug'
                required
                placeholder='support-bot'
                description='Generated from the name. Edit it if you need to.'
              />
            )}
          />
        </FieldGroup>
      </form>
    </Modal>
  );
}

export function CreateProjectDrawerTrigger({ orgId }: { orgId: string }) {
  const [open, setOpen] = useState(false);

  return (
    <>
      {/* ADMIN-only on the backend (infra/CLAUDE.md "Org authorization"): disabled with the reason for members. */}
      <RoleGate>
        <Button className='gap-1.5' type='primary' icon={<Icons.add size={17} />} onClick={() => setOpen(true)}>
          New project
        </Button>
      </RoleGate>
      <CreateProjectDrawer orgId={orgId} open={open} onOpenChange={setOpen} />
    </>
  );
}
