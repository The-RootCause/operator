import dagre from 'dagre';
import type { Node, Edge } from '@xyflow/react';
import type { AgentGraph, TimelineEvent } from '@/types/platform';

/**
 * Node placement used to be ~250 lines of hand-placed trigonometry (fixed angular sectors, a
 * radius stagger for crowded sectors, a `sin(angle)`-corrected pill offset) that kept needing a new
 * correction every time a denser real conversation exposed another overlap. Replaced outright with
 * a real graph library — `@xyflow/react` (MIT, the maintained successor to `reactflow`) for
 * rendering/interaction (pan, zoom, drag, built-in edge routing) plus `dagre` (MIT) for actual
 * layout: a plain 3-rank layered DAG, agent -> category -> leaf, which dagre lays out with zero
 * overlap by construction instead of by careful math. Both licenses verified directly from the
 * packed tarball's LICENSE file, matching this repo's existing diligence for `@lobehub/ui`.
 */

export type GroupKind = 'tool' | 'subagent' | 'knowledgeBase';

const GROUP_KINDS: GroupKind[] = ['tool', 'subagent', 'knowledgeBase'];

export const KIND_COLOR_VAR: Record<GroupKind, string> = {
  tool: 'var(--primary)',
  knowledgeBase: 'var(--success)',
  subagent: 'var(--warning)'
};

export const KIND_LABEL: Record<GroupKind, string> = {
  tool: 'Tool',
  knowledgeBase: 'Knowledge base',
  subagent: 'Subagent'
};

export interface LeafItem {
  id: string;
  kind: GroupKind;
  label: string;
  sublabel?: string;
  matchKey: string | null;
}

const USER_SIZE = { width: 84, height: 42 };
const HUB_SIZE = { width: 190, height: 74 };
const LEAF_SIZE = { width: 164, height: 58 };

/** Builds the flat leaf lists from the real graph data, independent of any layout engine — dagre
 * only ever sees ids + sizes, never has to know what a "tool" is. */
export function buildGraphModel(graph: AgentGraph) {
  const groups: Record<GroupKind, LeafItem[]> = {
    tool: graph.tools.map((t) => ({
      id: `tool:${t.id}`,
      kind: 'tool',
      label: t.slug ?? t.id,
      sublabel: t.kind ?? undefined,
      matchKey: t.slug
    })),
    subagent: graph.subagents.map((s) => ({
      id: `subagent:${s.id}`,
      kind: 'subagent',
      label: s.name ?? s.slug ?? s.id,
      sublabel: s.slug ?? undefined,
      matchKey: s.slug
    })),
    knowledgeBase: graph.knowledgeBases.map((k) => ({
      id: `kb:${k.id}`,
      kind: 'knowledgeBase',
      label: k.slug ?? k.id,
      matchKey: k.slug
    }))
  };
  const activeKinds = GROUP_KINDS.filter((k) => groups[k].length > 0);
  return { groups, activeKinds };
}

const EDGE_REST = { stroke: 'var(--ink-6)', strokeWidth: 2, strokeDasharray: '5 4' };

/** Real auto-layout: dagre lays out a plain layered DAG (user -> agent -> leaf, left to right) so
 * leaf nodes are automatically spread with real separation — no manual radius/angle bookkeeping.
 * The X-ray graph has no intermediate "Tools/Subagents" category pills: leaves hang directly off the
 * agent on dashed connectors, grouped by kind (tools first, then subagents, then KBs). */
export function layoutWithDagre(
  groups: Record<GroupKind, LeafItem[]>,
  activeKinds: GroupKind[],
  agentLabel: string
) {
  const g = new dagre.graphlib.Graph();
  g.setGraph({ rankdir: 'LR', nodesep: 56, ranksep: 96 });
  g.setDefaultEdgeLabel(() => ({}));

  // dagre mutates each node's own label object in place to write back its computed x/y — every
  // node needs its own fresh size object (a shared reference collapses them onto one position).
  g.setNode('user', { ...USER_SIZE });
  g.setNode('agent', { ...HUB_SIZE });
  g.setEdge('user', 'agent');
  for (const kind of activeKinds) {
    for (const item of groups[kind]) {
      g.setNode(item.id, { ...LEAF_SIZE });
      g.setEdge('agent', item.id);
    }
  }

  dagre.layout(g);

  const nodes: Node[] = [];
  const edges: Edge[] = [];

  const userPos = g.node('user');
  nodes.push({
    id: 'user',
    type: 'user',
    // Pin the User chip to the agent's vertical centre so the connector is a level line.
    position: { x: userPos.x - USER_SIZE.width / 2, y: g.node('agent').y - USER_SIZE.height / 2 },
    data: {},
    draggable: true,
    selectable: false
  });
  const agentPos = g.node('agent');
  nodes.push({
    id: 'agent',
    type: 'hub',
    position: { x: agentPos.x - HUB_SIZE.width / 2, y: agentPos.y - HUB_SIZE.height / 2 },
    data: { label: agentLabel },
    draggable: true,
    selectable: false
  });
  edges.push({
    id: 'e-user-agent',
    source: 'user',
    target: 'agent',
    type: 'straight',
    style: { stroke: 'var(--foreground)', strokeWidth: 2 }
  });

  for (const kind of activeKinds) {
    for (const item of groups[kind]) {
      const pos = g.node(item.id);
      nodes.push({
        id: item.id,
        type: 'leaf',
        position: { x: pos.x - LEAF_SIZE.width / 2, y: pos.y - LEAF_SIZE.height / 2 },
        data: { label: item.label, sublabel: item.sublabel, kind, matchKey: item.matchKey },
        draggable: true,
        selectable: false
      });
      edges.push({
        id: `e-agent-${item.id}`,
        source: 'agent',
        target: item.id,
        type: 'smoothstep',
        data: { kind },
        style: EDGE_REST
      });
    }
  }

  return { nodes, edges };
}

/** Which node id(s) (if any) this event should pulse, and whether it should pulse the center agent node too. */
export function targetsForEvent(
  event: TimelineEvent,
  groups: Record<GroupKind, LeafItem[]>
): { nodeIds: string[]; agent: boolean } {
  switch (event.type) {
    case 'tool_call': {
      const node = groups.tool.find((n) => n.matchKey === event.toolName);
      return { nodeIds: node ? [node.id] : [], agent: true };
    }
    case 'kb_retrieval':
      // No per-source KB attribution is available (see ConversationTimeline's KbRetrievalTimelineEvent
      // doc) — every linked knowledge base pulses together rather than guessing which one matched.
      return { nodeIds: groups.knowledgeBase.map((n) => n.id), agent: true };
    case 'agent_invocation_start': {
      if (event.isRoot) return { nodeIds: [], agent: true };
      const node = groups.subagent.find((n) => n.matchKey === event.agentSlug);
      return { nodeIds: node ? [node.id] : [], agent: true };
    }
    case 'agent_invocation_end':
      return { nodeIds: [], agent: event.isRoot };
    case 'message':
      return { nodeIds: [], agent: true };
    default:
      return { nodeIds: [], agent: false };
  }
}

export function truncateLabel(label: string, max = 16): string {
  return label.length > max ? `${label.slice(0, max - 1)}…` : label;
}
