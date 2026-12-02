'use client';

import type { CSSProperties } from 'react';
import { Handle, Position, type NodeProps, type NodeTypes } from '@xyflow/react';
import { Tooltip } from 'antd';
import { Icons } from '@/components/icons';
import { KIND_COLOR_VAR, KIND_LABEL, type GroupKind } from '../lib/xray-graph-model';
import styles from './xray-graph.module.css';

function UserNode() {
  return (
    <div className={styles.userNode}>
      <Handle type='source' position={Position.Right} className={styles.handle} />
      <Icons.user size={17} />
      User
    </div>
  );
}

function HubNode({ data }: NodeProps) {
  const active = Boolean((data as { active?: boolean }).active);
  const failed = (data as { failed?: string | null }).failed;
  return (
    <div
      className={`${styles.hubNode} ${active && !failed ? styles.active : ''} ${failed ? styles.failed : ''}`}
    >
      <Handle type='target' position={Position.Left} className={styles.handle} />
      <Handle type='source' position={Position.Right} className={styles.handle} />
      <span className={styles.hubHead}>
        <Icons.xray size={19} className={styles.hubIcon} />
        {data.label as string}
      </span>
      <span className={styles.hubSub}>{failed ?? 'Main agent'}</span>
    </div>
  );
}

function LeafNode({ data }: NodeProps) {
  const kind = data.kind as GroupKind;
  const label = data.label as string;
  const sublabel = data.sublabel as string | undefined;
  const active = Boolean((data as { active?: boolean }).active);
  const reached = (data as { reached?: boolean }).reached !== false;
  return (
    <Tooltip title={sublabel ? `${label} (${sublabel})` : label}>
      <div
        className={`${styles.leafNode} ${active ? styles.active : ''} ${reached ? '' : styles.unreached}`}
        style={{ '--node-color': KIND_COLOR_VAR[kind] } as CSSProperties}
      >
        <Handle type='target' position={Position.Left} className={styles.handle} />
        <span className={`${styles.leafLabel} ${kind === 'subagent' ? styles.sans : styles.mono}`}>
          {label}
        </span>
        <span className={styles.leafSublabel}>
          {KIND_LABEL[kind]}
          {reached ? (sublabel && sublabel !== label ? ` · ${sublabel}` : '') : ' · not reached'}
        </span>
      </div>
    </Tooltip>
  );
}

export const NODE_TYPES: NodeTypes = { user: UserNode, hub: HubNode, leaf: LeafNode };
