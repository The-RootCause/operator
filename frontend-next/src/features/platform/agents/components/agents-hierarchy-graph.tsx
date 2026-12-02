'use client';

import { useEffect, useMemo, useRef } from 'react';
import { useRouter } from 'next/navigation';
import {
  ReactFlow,
  ReactFlowProvider,
  Background,
  BaseEdge,
  BackgroundVariant,
  Handle,
  Position,
  type Node,
  type Edge,
  type NodeProps,
  type NodeTypes,
  type EdgeProps,
  type EdgeTypes,
  useReactFlow
} from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import { Icons } from '@/components/icons';
import { SYNC_STATUS_LABEL } from '@/components/platform/status-colors';
import { cn } from '@/lib/utils';
import type { Agent, AgentGraph, SyncStatus } from '@/types/platform';
import styles from './agents-hierarchy-graph.module.css';

/**
 * Agents "Flow" view (2026-11 redesign). A read-only left-to-right map of how
 * conversations route through this environment: the main agent (brand-bordered) delegates to its
 * subagents (blue edges + blue border), and every agent fans out to the tools and knowledge bases
 * it's granted (thin gray "uses" edges). Agents nothing delegates to are drawn dashed ("not
 * connected") — the same signal as the table view's "isn't reachable yet" callout.
 *
 * Data: the agents list plus one `GET .../agents/{id}/graph` per agent (passed in as `graphs` by
 * `agents-list-view.tsx`, which already fetches them for the table's capability columns). Subagent
 * edges come from each graph's `subagents` (the live `agent_subagent_edges` table); while a graph
 * is still loading, `Agent.parentAgentId` is used as a fallback edge so the tree doesn't flicker.
 * Positions follow the design's fixed geometry (see `LAYOUT`): the main agent on the left, its
 * subagents (and any not-yet-connected agents, dashed) in the next column, each leaf agent's tools /
 * knowledge bases to its right, and a delegating agent's own tools stacked beneath it. Drawn 1:1
 * when the tree fits the canvas, zoomed to fit otherwise. Clicking an agent node opens its editor.
 *
 * Not implemented from the design: drag-to-connect (creating a subagent edge by dragging between
 * nodes) — the subagents panel in the agent editor remains the way to add one.
 */

const AGENT_SIZE = { width: 230, height: 76 };
const LEAF_SIZE = { width: 168, height: 42 };
/** Canvas geometry from the design: 80px left inset, 440px between agent columns, leaves of a
 * leaf-agent 120px to its right, leaves of a delegating agent stacked 125px below it. */
const LAYOUT = {
  left: 80,
  top: 116,
  column: 440,
  /** Delegation trunk sits 120px right of the parent (design: parent right edge 310 → trunk 430). */
  trunk: 120,
  leafGapX: 120,
  leafGapY: 122,
  /** A delegating agent's own leaves start 20px in from its left edge; the "uses" line drops 100px in. */
  leafInsetX: 20,
  usesLineX: 100,
  leafPitch: 60,
  rowGap: 198
};

interface AgentNodeData {
  name: string;
  isMain: boolean;
  connected: boolean;
  isDelegate: boolean;
  modelName: string | null;
  syncStatus: SyncStatus;
  flags: { canDelegate: boolean; canReadOutput: boolean } | null;
  href: string;
  [key: string]: unknown;
}

interface LeafNodeData {
  label: string;
  kind: 'tool' | 'kb';
  [key: string]: unknown;
}

function AgentNode({ data }: NodeProps) {
  const d = data as unknown as AgentNodeData;
  return (
    <div
      className={cn(
        'flex h-full w-full cursor-pointer flex-col justify-center rounded-card px-4',
        d.isMain
          ? 'bg-card border-brand shadow-md gap-2 border-2'
          : d.isDelegate
            ? 'bg-card border-primary gap-2 border-(length:--border-width-thick)'
            : d.connected
              ? 'bg-card border-border-strong gap-2 border'
              : 'bg-surface-subtle border-ink-6 gap-1.5 border-(length:--border-width-thick) border-dashed'
      )}
      title={`${d.name} — click to open`}
    >
      <Handle type='target' position={Position.Left} className={styles.handle} />
      <div className='flex items-center gap-2'>
        {d.isMain ? (
          <Icons.xray size={20} className='text-brand shrink-0' />
        ) : (
          <Icons.agents size={20} className={cn('shrink-0', d.connected ? 'text-primary' : 'text-ink-4')} />
        )}
        <span
          className={cn('flex-1 truncate text-title font-semibold', d.connected ? 'text-ink' : 'text-ink-2')}
        >
          {d.name}
        </span>
        {d.isMain && (
          <span className='bg-brand-soft text-brand rounded-full px-[7px] py-px text-caption'>Main</span>
        )}
      </div>
      {d.flags ? (
        <div className='flex gap-1.5 text-caption'>
          {d.flags.canDelegate && (
            <span className='bg-primary-soft text-primary-text rounded-tag px-1.5 py-px'>delegates</span>
          )}
          {d.flags.canReadOutput && (
            <span className='bg-primary-soft text-primary-text rounded-tag px-1.5 py-px'>reads output</span>
          )}
        </div>
      ) : d.connected ? (
        <div className='text-ink-3 flex min-w-0 gap-2.5 text-xs'>
          <span className='flex min-w-0 items-center gap-[3px]'>
            <Icons.models size={14} className='shrink-0' />
            <span className='truncate'>{d.modelName ?? 'No model'}</span>
          </span>
        </div>
      ) : (
        <div className='text-ink-4 truncate text-xs'>
          {SYNC_STATUS_LABEL[d.syncStatus]} · not delegated to yet
        </div>
      )}
      <Handle type='source' position={Position.Right} className={styles.handle} />
      <Handle
        id='below'
        type='source'
        position={Position.Bottom}
        className={styles.handle}
        style={{ left: LAYOUT.usesLineX }}
      />
    </div>
  );
}

function LeafNode({ data }: NodeProps) {
  const d = data as unknown as LeafNodeData;
  return (
    <div
      className={cn(
        'flex h-full w-max items-center gap-2 rounded-tile border px-3.5 text-body whitespace-nowrap',
        d.kind === 'kb' ? 'bg-surface-subtle border-border-strong text-ink-3' : 'bg-card border-border-strong'
      )}
    >
      <Handle type='target' position={Position.Left} className={styles.handle} />
      <Handle
        id='above'
        type='target'
        position={Position.Top}
        className={styles.handle}
        style={{ left: LAYOUT.usesLineX - LAYOUT.leafInsetX }}
      />
      {d.kind === 'kb' ? (
        <Icons.book size={18} className='text-warning shrink-0' />
      ) : (
        <Icons.http size={18} className='text-primary shrink-0' />
      )}
      <span className={cn(d.kind === 'tool' && 'font-mono')}>{d.label}</span>
    </div>
  );
}

// Width estimate (14px padding ×2 + 18px icon + 8px gap + ~7.8px per mono / ~7px per sans glyph)
// — only used to decide whether the tree fits the canvas at 1:1.
const leafWidth = (leaf: { data: LeafNodeData }) =>
  Math.round(56 + leaf.data.label.length * (leaf.data.kind === 'tool' ? 7.8 : 7));

const NODE_TYPES: NodeTypes = { agent: AgentNode, leaf: LeafNode };

/**
 * Parent → child delegation route: horizontal out of the parent to a shared trunk
 * `LAYOUT.trunk` px to its right, down/up the trunk (always solid primary — it's the parent's
 * delegation spine), then across to the child: solid primary when the child is delegated to,
 * dashed `ink-6` when it's an unconnected agent parked in that column.
 */
function RouteEdge({ id, sourceX, sourceY, targetX, targetY, data }: EdgeProps) {
  const jx = sourceX + LAYOUT.trunk;
  const connected = (data as { connected?: boolean } | undefined)?.connected !== false;
  return (
    <>
      <BaseEdge
        id={`${id}-trunk`}
        path={`M ${sourceX} ${sourceY} H ${jx} V ${targetY}`}
        style={{ stroke: DELEGATE_STROKE, strokeWidth: 2 }}
      />
      <BaseEdge
        id={id}
        path={`M ${jx} ${targetY} H ${targetX}`}
        style={
          connected
            ? { stroke: DELEGATE_STROKE, strokeWidth: 2 }
            : { stroke: DISCONNECTED_STROKE, strokeWidth: 2, strokeDasharray: '5 4' }
        }
      />
    </>
  );
}

const EDGE_TYPES: EdgeTypes = { route: RouteEdge };

const DELEGATE_STROKE = 'var(--primary)';
const USES_STROKE = 'var(--connector)';
const DISCONNECTED_STROKE = 'var(--ink-6)';

function buildGraph(
  agents: Agent[],
  graphs: Map<string, AgentGraph | undefined>,
  modelNameById: Map<string, string>,
  mainAgentId: string | null,
  hrefFor: (agentId: string) => string
) {
  const ids = new Set(agents.map((a) => a.id));
  // parent -> child subagent edges, with the edge's permission flags when known.
  const delegateEdges: { from: string; to: string; canDelegate: boolean; canReadOutput: boolean }[] = [];
  for (const agent of agents) {
    const graph = graphs.get(agent.id);
    if (graph) {
      for (const s of graph.subagents) {
        if (ids.has(s.id)) {
          delegateEdges.push({ from: agent.id, to: s.id, canDelegate: s.canDelegate, canReadOutput: s.canReadOutput });
        }
      }
    } else if (agent.parentAgentId && ids.has(agent.parentAgentId) && !graphs.get(agent.parentAgentId)) {
      delegateEdges.push({ from: agent.parentAgentId, to: agent.id, canDelegate: true, canReadOutput: false });
    }
  }
  const childIds = new Set(delegateEdges.map((e) => e.to));
  const flagsByChild = new Map(delegateEdges.map((e) => [e.to, e] as const));
  const childrenOf = new Map<string, string[]>();
  for (const e of delegateEdges) childrenOf.set(e.from, [...(childrenOf.get(e.from) ?? []), e.to]);

  const leavesOf = (agentId: string): { id: string; data: LeafNodeData }[] => {
    const graph = graphs.get(agentId);
    if (!graph) return [];
    return [
      ...graph.tools.map((t) => ({ id: `t-${agentId}-${t.id}`, data: { label: t.slug ?? 'tool', kind: 'tool' as const } })),
      ...graph.knowledgeBases.map((kb) => ({
        id: `k-${agentId}-${kb.id}`,
        data: { label: kb.slug ?? 'knowledge base', kind: 'kb' as const }
      }))
    ];
  };

  // Roots: the main agent (its tree), then any other agent nothing delegates to. Agents not
  // reachable from the main agent are drawn as dashed "not connected" children of the main agent's
  // column — the design's "drop here to connect" slot — rather than as separate trees.
  const main = agents.find((a) => a.id === mainAgentId);
  const disconnected = agents.filter((a) => a.id !== mainAgentId && !childIds.has(a.id));

  const nodes: Node[] = [];
  const edges: Edge[] = [];
  const placed = new Set<string>();

  const pushAgent = (agent: Agent, x: number, y: number) => {
    const isMain = agent.id === mainAgentId;
    const edge = flagsByChild.get(agent.id);
    nodes.push({
      id: agent.id,
      type: 'agent',
      position: { x, y },
      style: { width: AGENT_SIZE.width, height: AGENT_SIZE.height },
      data: {
        name: agent.name,
        isMain,
        connected: isMain || childIds.has(agent.id),
        isDelegate: !isMain && !!edge,
        modelName: modelNameById.get(agent.modelConfigId) ?? null,
        syncStatus: agent.syncStatus,
        flags: edge && !isMain ? { canDelegate: edge.canDelegate, canReadOutput: edge.canReadOutput } : null,
        href: hrefFor(agent.id)
      } satisfies AgentNodeData
    });
  };

  const pushLeaf = (leaf: { id: string; data: LeafNodeData }, x: number, y: number) =>
    nodes.push({
      id: leaf.id,
      type: 'leaf',
      position: { x, y },
      // Auto width (measured by React Flow) like the design's content-sized chips.
      style: { height: LEAF_SIZE.height },
      data: { ...leaf.data, estWidth: leafWidth(leaf) },
      selectable: false
    });

  const usesEdge = (source: string, target: string, below: boolean): Edge => ({
    id: `u-${target}`,
    source,
    target,
    sourceHandle: below ? 'below' : undefined,
    targetHandle: below ? 'above' : undefined,
    type: below ? 'straight' : 'step',
    style: { stroke: USES_STROKE, strokeWidth: 2 }
  });

  /** Lays out `agentId`'s subtree with its top edge at `top`; returns the subtree's height. */
  const place = (agent: Agent, depth: number, top: number, extraChildren: Agent[] = []): number => {
    placed.add(agent.id);
    const x = LAYOUT.left + depth * LAYOUT.column;
    const children = [
      ...(childrenOf.get(agent.id) ?? []).map((id) => agents.find((a) => a.id === id)).filter(
        (a): a is Agent => !!a && !placed.has(a.id)
      ),
      ...extraChildren
    ];
    const leaves = leavesOf(agent.id);

    if (children.length === 0) {
      pushAgent(agent, x, top);
      leaves.forEach((leaf, i) => {
        pushLeaf(
          leaf,
          x + AGENT_SIZE.width + LAYOUT.leafGapX,
          top + (AGENT_SIZE.height - LEAF_SIZE.height) / 2 + i * LAYOUT.leafPitch
        );
        edges.push(usesEdge(agent.id, leaf.id, false));
      });
      return Math.max(
        AGENT_SIZE.height,
        (AGENT_SIZE.height - LEAF_SIZE.height) / 2 + (leaves.length - 1) * LAYOUT.leafPitch + LEAF_SIZE.height
      );
    }

    let cursor = top;
    const centers: number[] = [];
    for (const child of children) {
      const h = place(child, depth + 1, cursor);
      centers.push(cursor + AGENT_SIZE.height / 2);
      const connected = childIds.has(child.id);
      edges.push({
        id: `d-${agent.id}-${child.id}`,
        source: agent.id,
        target: child.id,
        type: 'route',
        data: { connected }
      });
      cursor += h + LAYOUT.rowGap;
    }
    const span = cursor - LAYOUT.rowGap - top;
    const y = Math.max(top, (centers[0] + centers[centers.length - 1]) / 2 - AGENT_SIZE.height / 2);
    pushAgent(agent, x, y);
    leaves.forEach((leaf, i) => {
      const leafY = y + AGENT_SIZE.height + LAYOUT.leafGapY + i * LAYOUT.leafPitch;
      // Leaves stack 20px in from the agent's left edge; the vertical "uses" line drops 100px in
      // and lands on the first leaf's top handle (leaves at x 100, line at x 180).
      pushLeaf(leaf, x + LAYOUT.leafInsetX, leafY);
      if (i === 0) edges.push(usesEdge(agent.id, leaf.id, true));
    });
    const own = y - top + AGENT_SIZE.height + (leaves.length ? LAYOUT.leafGapY + leaves.length * LAYOUT.leafPitch : 0);
    return Math.max(span, own);
  };

  let top = LAYOUT.top;
  if (main) {
    top += place(main, 0, top, disconnected) + LAYOUT.rowGap;
  }
  for (const agent of agents) {
    if (!placed.has(agent.id)) top += place(agent, 0, top) + LAYOUT.rowGap;
  }

    // "Not connected" routes first so solid delegate trunks draw on top where they overlap.
  edges.sort((a, b) => Number(a.data?.connected !== false) - Number(b.data?.connected !== false));
  return { nodes, edges };
}

function AgentsHierarchyGraphInner({
  agents,
  graphs,
  modelNameById,
  mainAgentId,
  orgId,
  projectId,
  envId
}: AgentsHierarchyGraphProps) {
  const router = useRouter();
  const containerRef = useRef<HTMLDivElement>(null);
  const flow = useReactFlow();

  const { nodes, edges } = useMemo(
    () =>
      buildGraph(agents, graphs, modelNameById, mainAgentId, (agentId) =>
        `/orgs/${orgId}/projects/${projectId}/env/${envId}/agents/${agentId}`
      ),
    [agents, graphs, modelNameById, mainAgentId, orgId, projectId, envId]
  );

  // Draw at 1:1 from the canvas origin (the design's fixed positions) when the map fits; only zoom
  // out to fit when the environment's tree is larger than the canvas.
  useEffect(() => {
    const el = containerRef.current;
    if (!el || nodes.length === 0) return;
    const maxX = Math.max(
      ...nodes.map((n) => n.position.x + (Number(n.style?.width) || Number(n.data.estWidth) || 0))
    );
    const maxY = Math.max(...nodes.map((n) => n.position.y + (Number(n.style?.height) || 0)));
    if (maxX + 40 > el.clientWidth || maxY + 72 > el.clientHeight) {
      void flow.fitView({ padding: 0.15, maxZoom: 1 });
    } else {
      void flow.setViewport({ x: 0, y: 0, zoom: 1 });
    }
  }, [nodes, flow]);

  return (
    <div ref={containerRef} className={styles.canvas} style={{ height: 'calc(100vh - 186px)', minHeight: 520 }}>
      <ReactFlow
        nodes={nodes}
        edges={edges}
        nodeTypes={NODE_TYPES}
        edgeTypes={EDGE_TYPES}
        defaultViewport={{ x: 0, y: 0, zoom: 1 }}
        proOptions={{ hideAttribution: true }}
        nodesConnectable={false}
        edgesFocusable={false}
        elementsSelectable={false}
        minZoom={0.3}
        maxZoom={1.5}
        onNodeClick={(_, node) => {
          if (node.type !== 'agent') return;
          const href = (node.data as unknown as AgentNodeData).href;
          if (href) router.push(href);
        }}
      >
        <Background variant={BackgroundVariant.Dots} gap={18} size={1} color='var(--border)' />
        <div className='bg-card border-border absolute right-4 bottom-4 z-10 flex overflow-hidden rounded-input border'>
          {(
            [
              ['Zoom in', <Icons.add key='in' size={18} />, () => void flow.zoomIn()],
              ['Zoom out', <Icons.remove key='out' size={18} />, () => void flow.zoomOut()],
              ['Fit view', <Icons.fitScreen key='fit' size={18} />, () => void flow.fitView({ padding: 0.15, maxZoom: 1 })]
            ] as const
          ).map(([label, icon, onClick], i) => (
            <button
              key={label}
              type='button'
              aria-label={label}
              title={label}
              onClick={onClick}
              className={cn('text-ink-2 hover:bg-hover-wash flex p-[7px] transition-colors', i > 0 && 'border-sidebar border-l')}
            >
              {icon}
            </button>
          ))}
        </div>
        <div className='bg-card border-border text-ink-3 absolute bottom-4 left-4 z-10 flex items-center gap-3.5 rounded-input border px-3 py-2 text-xs'>
          <LegendLine color={DELEGATE_STROKE} label='Delegates' />
          <LegendLine color={USES_STROKE} label='Uses' />
          <LegendLine color={DISCONNECTED_STROKE} label='Not connected' dashed />
        </div>
      </ReactFlow>
    </div>
  );
}

function LegendLine({ color, label, dashed }: { color: string; label: string; dashed?: boolean }) {
  return (
    <span className='inline-flex items-center gap-[5px]'>
      <span className='inline-block w-3.5' style={{ borderTop: `2px ${dashed ? 'dashed' : 'solid'} ${color}` }} />
      {label}
    </span>
  );
}

interface AgentsHierarchyGraphProps {
  agents: Agent[];
  graphs: Map<string, AgentGraph | undefined>;
  modelNameById: Map<string, string>;
  mainAgentId: string | null;
  orgId: string;
  projectId: string;
  envId: string;
}

/** View-only — no node-dragging persistence, no editing via the graph. */
export function AgentsHierarchyGraph(props: AgentsHierarchyGraphProps) {
  return (
    <ReactFlowProvider>
      <AgentsHierarchyGraphInner {...props} />
    </ReactFlowProvider>
  );
}
