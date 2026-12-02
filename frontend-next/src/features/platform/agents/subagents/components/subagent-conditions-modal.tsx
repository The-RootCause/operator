'use client';

import { Modal, Space, Typography } from 'antd';
import { ConditionsEditor } from './conditions-editor';
import type { SubagentEdgeView } from '@/types/platform';

const { Text } = Typography;

/**
 * "Customize" modal for one subagent edge, opened from the compact right-rail
 * `agents/components/subagents-panel.tsx` list — lets the user override this specific edge's
 * `entryCondition`/`exitCondition` (empty/unset means "inherited by default" — see
 * `subagents/api/service.ts`'s `SubagentEdgeFlags` doc comment) and the three permission flags,
 * without leaving `agent-form.tsx` for the full `subagents/[childAgentId]` detail page. Wraps the
 * SAME `ConditionsEditor` the full page uses (`showFlags` is the only behavior difference — see
 * that component's own header comment) rather than reimplementing condition-editing a second time —
 * same "extract, don't reimplement" discipline `tool-access-section.tsx`'s `ToolGrantDetailsModal`
 * already established for tool grants.
 *
 * `width={600}` (this codebase's "denser form" tier, see `features/platform/CLAUDE.md`'s "Drawers
 * retired" note) and `footer={null}` — `ConditionsEditor` already renders its own "Save conditions"
 * button inline (which also closes this modal via `onSaved`), so a modal-level Save/Cancel pair
 * would just duplicate it. Renders nothing while `edge` is `null` (no close-transition animation),
 * matching `ToolGrantDetailsModal`'s own `if (!grant) return null` precedent.
 */
export function SubagentConditionsModal({
  envId,
  agentId,
  edge,
  open,
  onClose
}: {
  envId: string;
  agentId: string;
  edge: SubagentEdgeView | null;
  open: boolean;
  onClose: () => void;
}) {
  if (!edge) return null;

  return (
    <Modal
      open={open}
      onCancel={onClose}
      width={600}
      footer={null}
      title={
        <Space size={8}>
          <Text strong>{edge.childName}</Text>
          <Text
            type='secondary'
            className='font-mono text-xs'
          >
            {edge.childSlug}
          </Text>
        </Space>
      }
    >
      <ConditionsEditor envId={envId} agentId={agentId} edge={edge} showFlags onSaved={onClose} />
    </Modal>
  );
}
