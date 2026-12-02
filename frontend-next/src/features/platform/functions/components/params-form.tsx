'use client';

/**
 * Run-params form generated from a function's `params` spec — used by the editor's test panel and
 * the conversation view's "Run function" modal. Values are kept as raw text and coerced with
 * `buildRunParams` (blank = omitted, so the server applies the param's default).
 */
import { Input, Select } from 'antd';
import { Mono } from '@/components/platform/ds';
import type { FunctionParamSpec } from '@/types/platform';

export function ParamsForm({
  params,
  values,
  errors,
  onChange
}: {
  params: Record<string, FunctionParamSpec> | undefined;
  values: Record<string, string>;
  errors?: Record<string, string>;
  onChange: (next: Record<string, string>) => void;
}) {
  const entries = Object.entries(params ?? {});
  if (entries.length === 0)
    return <div className='text-ink-4 text-meta'>This function takes no params.</div>;
  return (
    <div className='flex flex-col gap-3'>
      {entries.map(([name, spec]) => {
        const value = values[name] ?? '';
        const set = (v: string) => onChange({ ...values, [name]: v });
        const placeholder =
          spec.default !== undefined
            ? `Default: ${JSON.stringify(spec.default)}`
            : spec.required
              ? 'Required'
              : 'Optional';
        const error = errors?.[name];
        return (
          <label key={name} className='flex min-w-0 flex-col gap-1'>
            <span className='flex flex-wrap items-center gap-1.5 text-meta'>
              <Mono className='text-ink font-medium'>{name}</Mono>
              <span className='text-ink-5'>{spec.type}</span>
              {spec.required && <span className='text-danger-text'>*</span>}
              {spec.description && (
                <span className='text-ink-4 truncate'>— {spec.description}</span>
              )}
            </span>
            {spec.type === 'boolean' ? (
              <Select
                value={value}
                onChange={set}
                status={error ? 'error' : undefined}
                options={[
                  { value: '', label: placeholder },
                  { value: 'true', label: 'true' },
                  { value: 'false', label: 'false' }
                ]}
              />
            ) : spec.type === 'object' || spec.type === 'array' ? (
              <Input.TextArea
                value={value}
                onChange={(e) => set(e.target.value)}
                placeholder={spec.type === 'object' ? '{ }' : '[ ]'}
                autoSize={{ minRows: 2, maxRows: 8 }}
                status={error ? 'error' : undefined}
                className='font-mono text-xs'
              />
            ) : (
              <Input
                value={value}
                onChange={(e) => set(e.target.value)}
                placeholder={placeholder}
                inputMode={
                  spec.type === 'number' || spec.type === 'integer' ? 'decimal' : undefined
                }
                status={error ? 'error' : undefined}
              />
            )}
            {error && <span className='text-danger-text text-caption'>{error}</span>}
          </label>
        );
      })}
    </div>
  );
}
