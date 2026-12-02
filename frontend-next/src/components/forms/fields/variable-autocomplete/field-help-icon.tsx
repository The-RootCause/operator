'use client';

import { Icons } from '@/components/icons';
import { Tooltip } from 'antd';

/**
 * Small "(i)" icon + antd `Tooltip` — used in place of a `FieldDescription` paragraph wedged under
 * the field for one-line syntax help (e.g. the `{{input.x}}`/`{{state.x}}`/`{{vars.x}}` templating
 * note), so it doesn't render as a full paragraph under every templated field. `Tooltip` (not the
 * shared `Field`/`FieldDescription` primitives) is the natural fit here — a
 * plain antd component, not a new shadcn one, kept deliberately tiny and inline with the label.
 */
export function FieldHelpIcon({ tooltip }: { tooltip: string }) {
  return (
    <Tooltip title={tooltip}>
      <Icons.info
        size={13}
        className='text-muted-foreground inline-block cursor-help align-text-bottom'
      />
    </Tooltip>
  );
}
