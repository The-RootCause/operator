'use client';

/** Params card: one row per declared param (name, type, required, default, description). */
import { Input, Select, Switch } from 'antd';
import { Icons } from '@/components/icons';
import { PanelCard } from '@/features/platform/agents/components/list-primitives';
import { PARAM_TYPES, uid, type FunctionForm } from '../../lib/definition';
import { IssueList, type FormPatch } from './shared';

export function ParamsSection({
  form,
  issues,
  patch
}: {
  form: FunctionForm;
  issues: string[];
  patch: FormPatch;
}) {
  return (
    <PanelCard
      title='Params'
      action={
        <button
          type='button'
          onClick={() =>
            patch({
              params: [
                ...form.params,
                {
                  uid: uid('p'),
                  name: '',
                  type: 'string',
                  required: false,
                  defaultText: '',
                  description: ''
                }
              ]
            })
          }
          className='text-primary hover:text-primary-hover inline-flex items-center gap-1 font-medium'
        >
          <Icons.add size={15} /> Add param
        </button>
      }
      bodyClassName='flex flex-col gap-3'
    >
      {form.params.length === 0 ? (
        <span className='text-ink-4 text-meta'>
          No params. Manual runs may pass params; lifecycle runs use defaults.
        </span>
      ) : (
        form.params.map((p, i) => {
          const setP = (patchP: Partial<typeof p>) =>
            patch({
              params: form.params.map((x, j) => (j === i ? { ...x, ...patchP } : x))
            });
          return (
            <div
              key={p.uid}
              className='border-border flex min-w-0 flex-wrap items-center gap-2 rounded-input border p-2.5'
            >
              <Input
                value={p.name}
                onChange={(e) => setP({ name: e.target.value })}
                placeholder='name'
                className='w-36 font-mono text-xs'
                aria-label='Param name'
              />
              <Select
                value={p.type}
                onChange={(type) => setP({ type })}
                options={PARAM_TYPES.map((t) => ({ value: t, label: t }))}
                className='w-28'
                aria-label='Param type'
              />
              <div className='text-ink-3 flex items-center gap-1.5 text-meta'>
                <Switch
                  size='small'
                  checked={p.required}
                  onChange={(required) => setP({ required })}
                  aria-label='Required'
                />
                Required
              </div>
              <Input
                value={p.defaultText}
                onChange={(e) => setP({ defaultText: e.target.value })}
                placeholder='Default'
                className='w-32 font-mono text-xs'
                aria-label='Default value'
              />
              <Input
                value={p.description}
                onChange={(e) => setP({ description: e.target.value })}
                placeholder='Description'
                className='min-w-[140px] flex-1'
                aria-label='Param description'
              />
              <button
                type='button'
                aria-label='Remove param'
                onClick={() => patch({ params: form.params.filter((_, j) => j !== i) })}
                className='text-ink-4 hover:text-danger-text hover:bg-hover-wash rounded-nav flex size-8 shrink-0 items-center justify-center'
              >
                <Icons.close size={16} />
              </button>
            </div>
          );
        })
      )}
      <IssueList items={issues} />
    </PanelCard>
  );
}
