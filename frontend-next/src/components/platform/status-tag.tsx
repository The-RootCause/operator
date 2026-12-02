// Thin `Tag` wrapper so a status/result column renders through one enforced call site instead of
// pages importing antd's `Tag` + `STATUS_COLORS` separately (and being free to pass a raw color
// literal instead — see `status-colors.ts`).

import { Tag } from 'antd';
import { STATUS_COLORS, type StatusTone } from './status-colors';
import type { ReactNode } from 'react';

export function StatusTag({ tone, children }: { tone: StatusTone; children: ReactNode }) {
  return <Tag color={STATUS_COLORS[tone]}>{children}</Tag>;
}
