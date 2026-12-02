'use client';

import { useEffect, useMemo, useRef, useState } from 'react';
import {
  ReactFlow,
  ReactFlowProvider,
  Background,
  BackgroundVariant,
  Controls,
  useReactFlow
} from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import { Tooltip } from 'antd';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import type { AgentGraph, TimelineEvent } from '@/types/platform';
import { eventHasError } from './conversation-ui';
import styles from './xray-graph.module.css';
import {
  KIND_COLOR_VAR,
  buildGraphModel,
  layoutWithDagre,
  targetsForEvent,
  truncateLabel,
  type GroupKind
} from '../lib/xray-graph-model';
import { eventLabel, failureSubtitle } from '../lib/xray-events';
import { NODE_TYPES } from './xray-graph-nodes';
import { EventRail } from './xray-event-rail';

const SPEED_OPTIONS = [
  { value: 0.5, label: '0.5×' },
  { value: 1, label: '1×' },
  { value: 2, label: '2×' },
  { value: 4, label: '4×' }
];

const MIN_STEP_MS = 350;
const MAX_STEP_MS = 2200;

function XRayGraphInner({ graph, events }: { graph: AgentGraph; events: TimelineEvent[] }) {
  const { groups, activeKinds } = useMemo(() => buildGraphModel(graph), [graph]);
  const agentLabel = truncateLabel(graph.agent.name ?? graph.agent.slug ?? 'Agent', 20);
  const baseModel = useMemo(
    () => layoutWithDagre(groups, activeKinds, agentLabel),
    [groups, activeKinds, agentLabel]
  );

  // Opens on the first failed step (e.g. lands on "Oracle failed"); otherwise the first event.
  const [index, setIndex] = useState(() =>
    Math.max(
      0,
      events.findIndex((e) => eventHasError(e))
    )
  );
  const [playing, setPlaying] = useState(false);
  const [speed, setSpeed] = useState(1);
  const [pulsingIds, setPulsingIds] = useState<Set<string>>(new Set());
  const [agentPulsing, setAgentPulsing] = useState(false);
  const timerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const pulseClearRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const { fitView } = useReactFlow();

  const hasEvents = events.length > 0;

  useEffect(() => {
    const raf = requestAnimationFrame(() => fitView({ padding: 0.2, duration: 250 }));
    return () => cancelAnimationFrame(raf);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [baseModel]);

  function fire(i: number) {
    const event = events[i];
    if (!event) return;
    const { nodeIds, agent } = targetsForEvent(event, groups);
    setPulsingIds(new Set(nodeIds));
    setAgentPulsing(agent);
    if (pulseClearRef.current) clearTimeout(pulseClearRef.current);
    pulseClearRef.current = setTimeout(() => {
      setPulsingIds(new Set());
      setAgentPulsing(false);
    }, 900);
  }

  useEffect(() => {
    fire(index);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [index]);

  useEffect(() => {
    if (!playing || !hasEvents) return;
    if (index >= events.length - 1) {
      setPlaying(false);
      return;
    }
    const current = events[index];
    const next = events[index + 1];
    const realGapMs =
      next && current
        ? new Date(next.timestamp).getTime() - new Date(current.timestamp).getTime()
        : MIN_STEP_MS;
    const stepMs = Math.min(MAX_STEP_MS, Math.max(MIN_STEP_MS, realGapMs)) / speed;
    timerRef.current = setTimeout(
      () => setIndex((i) => Math.min(i + 1, events.length - 1)),
      stepMs
    );
    return () => {
      if (timerRef.current) clearTimeout(timerRef.current);
    };
  }, [playing, index, speed, hasEvents, events]);

  useEffect(
    () => () => {
      if (timerRef.current) clearTimeout(timerRef.current);
      if (pulseClearRef.current) clearTimeout(pulseClearRef.current);
    },
    []
  );

  function togglePlay() {
    if (!hasEvents) return;
    if (!playing && index >= events.length - 1) setIndex(0);
    setPlaying((p) => !p);
  }

  const currentEvent = events[index];

  // Fresh node/edge arrays each render carrying the current highlight state — the underlying
  // dagre-computed positions (`baseModel`) never change, only `data.active`/edge styling do.
  // Presentational only (2026-11 redesign): leaves no event up to the current playback
  // step has touched render dashed/"not reached"; the agent node turns red while the current step
  // is a failed root turn. Derived from the same `targetsForEvent` mapping playback already uses.
  const reachedIds = useMemo(() => {
    const set = new Set<string>();
    for (let i = 0; i <= index && i < events.length; i++) {
      for (const id of targetsForEvent(events[i], groups).nodeIds) set.add(id);
    }
    return set;
  }, [events, groups, index]);
  const agentFailed =
    currentEvent &&
    currentEvent.type === 'agent_invocation_end' &&
    currentEvent.isRoot &&
    currentEvent.error
      ? failureSubtitle(currentEvent.error)
      : null;

  const nodes = useMemo(
    () =>
      baseModel.nodes.map((n) =>
        n.id === 'agent'
          ? { ...n, data: { ...n.data, active: agentPulsing, failed: agentFailed } }
          : n.id === 'user'
            ? n
            : {
                ...n,
                data: {
                  ...n.data,
                  active: pulsingIds.has(n.id),
                  reached: !hasEvents || reachedIds.has(n.id)
                }
              }
      ),
    [baseModel.nodes, agentPulsing, pulsingIds, agentFailed, reachedIds, hasEvents]
  );
  const edges = useMemo(
    () =>
      baseModel.edges.map((e) => {
        const active = pulsingIds.has(e.target);
        const kind = (e.data as { kind?: GroupKind } | undefined)?.kind;
        if (active) {
          return {
            ...e,
            animated: true,
            style: {
              ...e.style,
              stroke: kind ? KIND_COLOR_VAR[kind] : 'var(--primary)',
              strokeWidth: 2,
              opacity: 1
            }
          };
        }
        // A leaf the playback has already reached gets a solid connector; unreached stay dashed.
        return kind && reachedIds.has(e.target)
          ? { ...e, style: { stroke: 'var(--border-strong)', strokeWidth: 2 } }
          : e;
      }),
    [baseModel.edges, pulsingIds, reachedIds]
  );

  const lastIndex = Math.max(events.length - 1, 1);
  const currentFailed = currentEvent ? eventHasError(currentEvent) : false;

  return (
    <div className='flex min-h-0 flex-1 flex-col lg:flex-row'>
      <div className='flex min-w-0 flex-1 flex-col px-4 py-6 md:px-8'>
        <div
          className={cn(
            styles.canvas,
            'border-border relative min-h-[460px] flex-1 rounded-card border'
          )}
        >
          <ReactFlow
            nodes={nodes}
            edges={edges}
            nodeTypes={NODE_TYPES}
            fitView
            fitViewOptions={{ padding: 0.25, maxZoom: 1 }}
            proOptions={{ hideAttribution: true }}
            nodesConnectable={false}
            edgesFocusable={false}
            minZoom={0.4}
            maxZoom={1.5}
          >
            <Background variant={BackgroundVariant.Dots} gap={18} size={1} color='var(--border)' />
            <Controls showInteractive={false} position='top-right' />
          </ReactFlow>

          <div className='bg-card border-border absolute right-4 bottom-4 left-4 z-10 flex h-14 items-center gap-3.5 rounded-tile border px-3.5 shadow-md'>
            <Tooltip title={playing ? 'Pause' : 'Play'}>
              <button
                type='button'
                disabled={!hasEvents}
                onClick={togglePlay}
                aria-label={playing ? 'Pause' : 'Play'}
                className='bg-inverse text-inverse-foreground flex size-8 shrink-0 items-center justify-center rounded-full disabled:opacity-40'
              >
                {playing ? <Icons.pause size={16} /> : <Icons.play size={16} />}
              </button>
            </Tooltip>
            <div
              className='relative mx-1.5 h-1 min-w-[160px] flex-1'
              role='slider'
              aria-label='Playback step'
              aria-valuemin={1}
              aria-valuemax={Math.max(events.length, 1)}
              aria-valuenow={index + 1}
              tabIndex={hasEvents ? 0 : -1}
              onKeyDown={(e) => {
                if (e.key === 'ArrowRight') {
                  setPlaying(false);
                  setIndex((i) => Math.min(i + 1, events.length - 1));
                } else if (e.key === 'ArrowLeft') {
                  setPlaying(false);
                  setIndex((i) => Math.max(i - 1, 0));
                }
              }}
            >
              <div className='bg-sidebar absolute inset-0 rounded-full' />
              <div
                className='bg-ink absolute inset-y-0 left-0 rounded-full'
                style={{ width: hasEvents ? `${(index / lastIndex) * 100}%` : 0 }}
              />
              {events.map((event, i) => {
                const isCurrent = i === index;
                const failed = eventHasError(event);
                return (
                  <Tooltip key={i} title={eventLabel(event)}>
                    <button
                      type='button'
                      aria-label={`Step ${i + 1}`}
                      onClick={() => {
                        setPlaying(false);
                        setIndex(i);
                      }}
                      className={cn(
                        'absolute top-1/2 -translate-x-1/2 -translate-y-1/2 rounded-full',
                        isCurrent
                          ? cn(
                              'border-card size-4 border-[3px] ring-1',
                              failed ? 'bg-danger ring-danger' : 'bg-ink ring-ink'
                            )
                          : cn('size-3', i < index ? 'bg-ink' : 'bg-ink-6')
                      )}
                      style={{ left: `${(i / lastIndex) * 100}%` }}
                    />
                  </Tooltip>
                );
              })}
            </div>
            <span className='text-ink max-w-[280px] shrink-0 truncate text-body'>
              {hasEvents && currentEvent ? (
                <>
                  Step {index + 1} of {events.length} ·{' '}
                  <span className={currentFailed ? 'text-danger' : 'text-ink-2'}>
                    {eventLabel(currentEvent)}
                  </span>
                </>
              ) : (
                'Nothing recorded yet'
              )}
            </span>
            <Tooltip title='Playback speed'>
              <button
                type='button'
                onClick={() => {
                  const i = SPEED_OPTIONS.findIndex((o) => o.value === speed);
                  setSpeed(SPEED_OPTIONS[(i + 1) % SPEED_OPTIONS.length].value);
                }}
                className='border-border text-ink hover:bg-hover-wash shrink-0 rounded-nav border px-2 py-[3px] font-mono text-xs'
              >
                {SPEED_OPTIONS.find((o) => o.value === speed)?.label ?? `${speed}×`}
              </button>
            </Tooltip>
          </div>
        </div>
      </div>

      <EventRail
        events={events}
        activeIndex={index}
        onSelect={(i) => {
          setPlaying(false);
          setIndex(i);
        }}
      />
    </div>
  );
}

export function XRayGraph(props: { graph: AgentGraph; events: TimelineEvent[] }) {
  return (
    <ReactFlowProvider>
      <XRayGraphInner {...props} />
    </ReactFlowProvider>
  );
}
