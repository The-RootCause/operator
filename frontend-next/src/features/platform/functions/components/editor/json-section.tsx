'use client';

/** Code view: the whole definition as JSON (the `yaml` package isn't a dependency). */
import { Input } from 'antd';
import { Mono } from '@/components/platform/ds';
import { PanelCard } from '@/features/platform/agents/components/list-primitives';

export function JsonSection({
  text,
  error,
  slug,
  onChange
}: {
  text: string;
  error: string | null;
  slug: string;
  onChange: (text: string) => void;
}) {
  return (
    <PanelCard title='function definition (JSON)' bodyClassName='flex flex-col gap-2'>
      <Input.TextArea
        value={text}
        onChange={(e) => onChange(e.target.value)}
        autoSize={{ minRows: 20, maxRows: 60 }}
        spellCheck={false}
        status={error ? 'error' : undefined}
        className='font-mono text-xs leading-relaxed'
        aria-label='Function definition JSON'
      />
      {error ? (
        <span className='text-danger-text text-caption'>{error}</span>
      ) : (
        <span className='text-ink-4 text-caption'>
          Same content as <Mono>functions/{slug || '<slug>'}/function.yaml</Mono>, as JSON. Valid
          edits apply to the form immediately.
        </span>
      )}
    </PanelCard>
  );
}
