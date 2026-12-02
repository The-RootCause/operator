'use client';

import { Segmented, Tooltip } from 'antd';
import type { SubagentEdgeMode } from '@/types/platform';

/** One-line explanation of the two edge modes (docs/agent-routing.md). */
export const SUBAGENT_MODE_HELP =
  'Delegate: the subagent runs as a tool and returns its answer to this agent. ' +
  'Transfer: the subagent takes over the conversation until it hands it back.';

const OPTIONS: { value: SubagentEdgeMode; label: string }[] = [
  { value: 'DELEGATE', label: 'Delegate' },
  { value: 'TRANSFER', label: 'Transfer' }
];

/** Delegate / Transfer switch for one subagent edge. An edge without a mode is a Delegate edge. */
export function SubagentModeControl({
  mode,
  onChange,
  disabled,
  childName,
  size = 'small'
}: {
  mode: SubagentEdgeMode | undefined;
  onChange: (mode: SubagentEdgeMode) => void;
  disabled?: boolean;
  childName: string;
  size?: 'small' | 'middle';
}) {
  return (
    <Tooltip title={SUBAGENT_MODE_HELP}>
      <span
        onClick={(e) => e.stopPropagation()}
        onKeyDown={(e) => e.stopPropagation()}
        role='presentation'
      >
        <Segmented<SubagentEdgeMode>
          size={size}
          value={mode ?? 'DELEGATE'}
          options={OPTIONS}
          disabled={disabled}
          onChange={(value) => onChange(value)}
          aria-label={`How this agent reaches ${childName}`}
        />
      </span>
    </Tooltip>
  );
}
