'use client';

import { Icons } from '@/components/icons';
import { environmentVariablesQueryOptions } from '@/features/platform/environment-variables/api/queries';
import { stateVariablesQueryOptions } from '@/features/platform/state-variables/api/queries';
import { useQuery } from '@tanstack/react-query';
import { Button, Empty, Popover, Typography } from 'antd';
import * as React from 'react';
import { toast } from 'sonner';

const { Text, Paragraph } = Typography;

/**
 * Small helper button + `Popover` listing every `{{...}}` reference this environment/tool actually
 * has available — this environment's `vars` (fetched live), its declared `state` registry (fetched
 * live — `state_variable_declarations`, added alongside `vars`' equivalent for the `{{state.*}}`
 * namespace), and the tool's own declared `jsonSchema` top-level property names (as `input.<name>`).
 * A JavaScript tool can still write any `state` key at runtime whether or not it's declared here
 * (`state.set` isn't restricted to this registry), so the free-form "reference any key" note stays
 * alongside the declared list rather than being replaced by it.
 *
 * Cursor-aware insertion into the currently-focused HTTP URL/body/JS code field would need each of
 * those fields to expose an imperative ref + selection API this codebase's `Textarea`/`Input`
 * wrappers don't have; copying to the clipboard is the fallback for exactly this case and works uniformly regardless of which field has
 * focus.
 */
export function VariableReferenceHelper({
  envId,
  inputNames,
  showInput = true,
  variant = 'button'
}: {
  envId: string;
  inputNames: string[];
  /** `false` hides the `input.*` group — e.g. agent instructions, where no call arguments exist yet. */
  showInput?: boolean;
  /** `'link'` renders the design's quiet card-header trigger ("Insert variable {{") instead of a button. */
  variant?: 'button' | 'link';
}) {
  const [open, setOpen] = React.useState(false);
  const { data: variables } = useQuery({ ...environmentVariablesQueryOptions(envId), enabled: open });
  const { data: stateVariables } = useQuery({ ...stateVariablesQueryOptions(envId), enabled: open });

  async function copyReference(reference: string) {
    setOpen(false);
    try {
      await navigator.clipboard.writeText(`{{${reference}}}`);
      toast.success(`Copied {{${reference}}}`);
    } catch {
      toast.error('Could not copy to clipboard');
    }
  }

  const content = (
    <div style={{ width: 320, maxHeight: 360, overflowY: 'auto' }}>
      <Paragraph type='secondary' style={{ fontSize: 'var(--font-size-xs)' }}>
        Click to copy a reference, then paste it where you need it (or type {'{{'} in the editor for
        inline autocomplete). Resolved server-side at call time.
      </Paragraph>

      {showInput && (
        <>
          <Text strong style={{ fontSize: 'var(--font-size-xs)' }}>
            input.* — this tool&apos;s own parameters
          </Text>
          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6, margin: '8px 0 16px' }}>
            {inputNames.length === 0 ? (
              <Text type='secondary' style={{ fontSize: 'var(--font-size-xs)' }}>
                Add parameters on the Parameters tab first.
              </Text>
            ) : (
              inputNames.map((name) => (
                <Button key={name} size='small' onClick={() => copyReference(`input.${name}`)}>
                  input.{name}
                </Button>
              ))
            )}
          </div>
        </>
      )}

      <Text strong style={{ fontSize: 'var(--font-size-xs)' }}>
        vars.* — this environment&apos;s variables
      </Text>
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6, margin: '8px 0 16px' }}>
        {!variables ? (
          <Text type='secondary' style={{ fontSize: 'var(--font-size-xs)' }}>
            Loading…
          </Text>
        ) : variables.length === 0 ? (
          <Empty description='No environment variables yet.' image={Empty.PRESENTED_IMAGE_SIMPLE} />
        ) : (
          variables.map((v) => (
            <Button key={v.id} size='small' onClick={() => copyReference(`vars.${v.key}`)}>
              vars.{v.key}
            </Button>
          ))
        )}
      </div>

      <Text strong style={{ fontSize: 'var(--font-size-xs)' }}>
        state.* — this environment&apos;s declared state variables
      </Text>
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6, margin: '8px 0 4px' }}>
        {!stateVariables ? (
          <Text type='secondary' style={{ fontSize: 'var(--font-size-xs)' }}>
            Loading…
          </Text>
        ) : stateVariables.length === 0 ? (
          <Empty description='No state variables declared yet.' image={Empty.PRESENTED_IMAGE_SIMPLE} />
        ) : (
          stateVariables.map((v) => (
            <Button key={v.id} size='small' onClick={() => copyReference(`state.${v.key}`)}>
              state.{v.key}
            </Button>
          ))
        )}
      </div>
      <Paragraph type='secondary' style={{ fontSize: 'var(--font-size-xs)', margin: '8px 0 0' }}>
        A JavaScript tool can still write any key at runtime (e.g. <Text code>state.lastOrderId</Text>)
        even if it isn&apos;t declared above. Reference any key with <Text code>state.&lt;key&gt;</Text>.
      </Paragraph>
    </div>
  );

  return (
    <Popover
      title='Variable references'
      trigger='click'
      open={open}
      onOpenChange={setOpen}
      content={content}
      placement='bottomRight'
    >
      {variant === 'link' ? (
        <button
          type='button'
          className='text-ink-4 hover:text-ink inline-flex items-center gap-1.5 text-meta transition-colors'
        >
          Insert variable
          <span className='border-border bg-surface-subtle text-ink-3 rounded-tag border px-1 font-mono text-caption leading-4'>
            {'{{'}
          </span>
        </button>
      ) : (
        <Button icon={<Icons.variables size={14} />} size='small'>
          Insert variable
        </Button>
      )}
    </Popover>
  );
}
