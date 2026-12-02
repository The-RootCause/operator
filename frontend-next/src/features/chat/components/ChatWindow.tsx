'use client';

// Live chat used by the agent editor's Chat modal (`agent-form.tsx`). 2026-11 redesign: bubbles,
// avatars and inline step rows match the conversation Transcript tab — user bubble
// blue on the right, agent bubble on the sunken surface with the brand agent glyph, tool calls /
// hand-offs as small mono chips between them — plus a rounded composer. The SSE turn handling
// (`streamConversationTurn`, debug log capture, connection status) is unchanged.

import { useEffect, useRef, useState, type RefObject } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Drawer, Tooltip } from 'antd';
import { Icons } from '@/components/icons';
import { cn } from '@/lib/utils';
import { errorSummary } from '@/features/platform/conversations/lib/format';
import { endHandoff, subscribeHandoffEvents, useStartConversation, streamConversationTurn, type ChatStreamEvent } from '../api';
import {
  clockPinRequest,
  EMPTY_CLOCK_PIN,
  initialStateDraft,
  isClockField,
  parseInitialState,
  type ClockPinDraft
} from '../lib/initial-state';
import { InitialStatePanel } from './InitialStatePanel';
import { EMPTY_TURN, appendToken, finishTurn, startHop, type HopReply, type TurnHops } from '../lib/hops';
import { agentLabel, hopCapSummary, routingStreamSummary } from '@/features/platform/conversations/lib/routing';
import { stateVariablesQueryOptions } from '@/features/platform/state-variables/api/queries';
import { getErrorMessage, getFieldError } from '@/lib/platform-api/errors';
import { conversationKeys } from '@/features/platform/conversations/api/queries';
import { toolCallHistoryKeys } from '@/features/platform/tool-call-history/api/queries';
import { agentConversationCountKeys } from '@/features/platform/agents/api/queries';
import type { ChatMessage, ConnectionStatus, DebugEventCategory, DebugLogEntry } from './chat-window-types';
import { DebugEventsPanel } from './ChatDebugEvents';
import { ActivityLine, ChatBubble } from './ChatBubbles';
import { ChatWindowHeader } from './ChatWindowHeader';

export function ChatWindow({
  envId,
  agentId,
  composerRef
}: {
  envId: string;
  agentId: string;
  /** Lets a host (the agent editor's chat Modal) move focus to the composer once it has opened. */
  composerRef?: RefObject<HTMLInputElement | null>;
}) {
  const queryClient = useQueryClient();
  const localComposerRef = useRef<HTMLInputElement | null>(null);
  const inputRef = composerRef ?? localComposerRef;

  // The chat opens to type into (focus used to land on the host Modal's Close button). This
  // mount-time focus covers the first open — this component is lazy-loaded after the Modal is
  // already open — and the host's `composerRef` + `afterOpenChange` covers later opens, after the
  // Modal's own open-time focus handling has run.
  useEffect(() => {
    inputRef.current?.focus();
  }, [inputRef]);
  const [draft, setDraft] = useState('');
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [streamingBuffer, setStreamingBuffer] = useState('');
  const [status, setStatus] = useState<ConnectionStatus>('idle');
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  /** The agent whose hop failed (SSE `error.agent`); null = unattributed (older backends). */
  const [errorAgent, setErrorAgent] = useState<string | null>(null);
  const [debugOpen, setDebugOpen] = useState(false);
  const [debugLog, setDebugLog] = useState<DebugLogEntry[]>([]);
  const [expandedIds, setExpandedIds] = useState<Set<string>>(new Set());
  const [categoryFilter, setCategoryFilter] = useState<'ALL' | DebugEventCategory>('ALL');

  const conversationIdRef = useRef<string | null>(null);
  const relayedTurnRef = useRef(false);
  const [handoffActive, setHandoffActive] = useState(false);
  const closeStreamRef = useRef<(() => void) | null>(null);
  const toolCallInfoRef = useRef<Map<string, { toolName: string; startedAt: number }>>(new Map());
  // Agent routing: hops of the streaming turn (each hop's text is its own reply, attributed to its
  // agent) and how many of the turn's replies are already on screen.
  const turnRef = useRef<TurnHops>(EMPTY_TURN);
  const shownRepliesRef = useRef(0);
  const [streamingAgent, setStreamingAgent] = useState<string | null>(null);
  const debugLogListRef = useRef<HTMLDivElement | null>(null);
  const startConversation = useStartConversation(envId, agentId);

  // "Initial state" editor — only before the conversation exists (the start request carries it).
  const { data: declarations = [] } = useQuery(stateVariablesQueryOptions(envId));
  const [conversationStarted, setConversationStarted] = useState(false);
  const [initialStateOpen, setInitialStateOpen] = useState(false);
  const [initialStateText, setInitialStateText] = useState<string | null>(null);
  const [initialStateError, setInitialStateError] = useState<string | null>(null);
  const [clockPin, setClockPin] = useState<ClockPinDraft>(EMPTY_CLOCK_PIN);
  const initialStateValue = initialStateText ?? initialStateDraft(declarations);

  // The sidebar's Conversations / Tool calls badges (and the Conversations / Tool calls
  // pages) are plain cached queries — nothing told them a test chat just created rows, so they sat
  // at 0 until a full reload. Refresh them when a conversation is created and when a turn ends.
  function refreshActivityCounts() {
    void queryClient.invalidateQueries({ queryKey: conversationKeys.all });
    void queryClient.invalidateQueries({ queryKey: toolCallHistoryKeys.all });
    void queryClient.invalidateQueries({ queryKey: agentConversationCountKeys.all });
  }

  function logDebugEvent(category: DebugEventCategory, summary: string, payload?: unknown) {
    setDebugLog((prev) => [...prev, { id: `evt-${Date.now()}-${prev.length}`, timestamp: Date.now(), category, summary, payload }]);
  }

  useEffect(() => {
    if (!debugOpen || debugLog.length === 0) return;
    const el = debugLogListRef.current;
    if (el) el.scrollTop = el.scrollHeight;
  }, [debugOpen, debugLog]);

  async function handleSend() {
    const text = draft.trim();
    if (!text || status === 'connecting' || status === 'open') return;

    // Validate the initial state before anything is shown as sent, so a mistake keeps the draft.
    let initialState: Record<string, unknown> = {};
    let clockRequest: { clockOverride?: string; clockFrozen?: boolean } = {};
    if (!conversationIdRef.current) {
      const parsed = parseInitialState(initialStateValue, declarations);
      if (!parsed.ok) {
        setInitialStateError(parsed.error);
        setInitialStateOpen(true);
        return;
      }
      const clock = clockPinRequest(clockPin);
      if (!clock.ok) {
        setInitialStateError(clock.error);
        setInitialStateOpen(true);
        return;
      }
      initialState = parsed.state;
      clockRequest = clock.request;
      setInitialStateError(null);
    }

    const userAt = Date.now();
    setMessages((prev) => [...prev, { id: `user-${userAt}`, role: 'user', content: text, at: userAt }]);
    setDraft('');
    setStreamingBuffer('');
    setErrorMessage(null);
    setErrorAgent(null);
    setStatus('connecting');
    logDebugEvent('LIFECYCLE', 'Turn started', { message: text });

    try {
      if (!conversationIdRef.current) {
        const { id, state, openingMessages = [] } = await startConversation.mutateAsync({ state: initialState, ...clockRequest });
        conversationIdRef.current = id;
        setConversationStarted(true);
        logDebugEvent('LIFECYCLE', 'Conversation started', { conversationId: id, initialState: state, ...clockRequest });
        // `conversation.started` functions' output: assistant messages that open the conversation,
        // shown before the user's first message (which was already put on screen above).
        const openers = openingMessages.filter((m) => m.content?.trim());
        if (openers.length > 0) {
          const opening = openers.map(
            (m, i): ChatMessage => ({
              id: `opening-${m.id}`,
              role: 'assistant',
              content: m.content,
              functionSlug: m.functionSlug,
              at: userAt - openers.length + i
            })
          );
          setMessages((prev) => {
            const userIndex = prev.findIndex((m) => m.id === `user-${userAt}`);
            if (userIndex < 0) return [...opening, ...prev];
            return [...prev.slice(0, userIndex), ...opening, ...prev.slice(userIndex)];
          });
          logDebugEvent('MESSAGE', `${openers.length} opening message${openers.length === 1 ? '' : 's'}`, openers);
        }
        refreshActivityCounts();
      }
    } catch (err) {
      const fieldError = getFieldError(err);
      if (
        fieldError &&
        (fieldError.field === 'state' || fieldError.field.startsWith('state.') || isClockField(fieldError.field))
      ) {
        // A backend 400 on the initial state: show it inline and give the message back.
        setMessages((prev) => prev.slice(0, -1));
        setDraft(text);
        setStatus('idle');
        setInitialStateError(fieldError.message);
        setInitialStateOpen(true);
        return;
      }
      setStatus('error');
      setErrorMessage(getErrorMessage(err, 'Could not start the conversation (see console/network tab).'));
      return;
    }

    turnRef.current = EMPTY_TURN;
    shownRepliesRef.current = 0;
    setStreamingAgent(null);
    const showReplies = (replies: HopReply[]) => {
      const fresh = replies.slice(shownRepliesRef.current);
      shownRepliesRef.current = replies.length;
      if (fresh.length === 0) return;
      const at = Date.now();
      setMessages((prev) => [
        ...prev,
        ...fresh.map((r, i): ChatMessage => ({
          id: `assistant-${at}-${i}`,
          role: 'assistant',
          content: r.text,
          agentName: r.agent ? agentLabel(r.agent) : null,
          at: at + i
        }))
      ]);
    };
    const conversationId = conversationIdRef.current;
    closeStreamRef.current?.();
    closeStreamRef.current = streamConversationTurn(conversationId, text, (event: ChatStreamEvent) => {
      switch (event.type) {
        case 'token':
          setStatus('open');
          turnRef.current = appendToken(turnRef.current, event.token);
          setStreamingBuffer(turnRef.current.buffer);
          break;
        case 'agent': {
          // A new hop: the previous hop's text becomes its own reply bubble.
          turnRef.current = startHop(turnRef.current, event.agent);
          showReplies(turnRef.current.replies);
          setStreamingBuffer('');
          setStreamingAgent(event.agent ? agentLabel(event.agent) : null);
          if (event.hop > 1) logDebugEvent('LIFECYCLE', `${agentLabel(event.agent)} answers (hop ${event.hop})`, event);
          break;
        }
        case 'agent_transfer':
        case 'agent_return':
          logDebugEvent('ROUTING', routingStreamSummary(event.type === 'agent_transfer' ? 'transfer' : 'return', event), event);
          void queryClient.invalidateQueries({ queryKey: conversationKeys.activeAgent(conversationId) });
          break;
        case 'hop_cap_reached':
          logDebugEvent('ROUTING', hopCapSummary(event), event);
          break;
        case 'tool_call.start':
          toolCallInfoRef.current.set(event.id, { toolName: event.toolName, startedAt: Date.now() });
          logDebugEvent('TOOL_CALL', `${event.toolName} called`, { id: event.id, toolName: event.toolName, args: event.args });
          break;
        case 'tool_call.end': {
          const info = toolCallInfoRef.current.get(event.id);
          const toolName = info?.toolName ?? event.id;
          // The server's measured execution time — never the gap between SSE receive times, which
          // is ~0ms whenever start/end are flushed together (showed 0ms/1ms for 119-399ms
          // calls). The client-side gap is only a fallback for an older backend without the field.
          const latencyMs =
            typeof event.latencyMs === 'number' ? event.latencyMs : info ? Date.now() - info.startedAt : undefined;
          toolCallInfoRef.current.delete(event.id);
          logDebugEvent(
            'TOOL_CALL',
            latencyMs !== undefined ? `${toolName} → ${latencyMs}ms` : `${toolName} completed`,
            { id: event.id, toolName, result: event.result, latencyMs }
          );
          break;
        }
        case 'delegation.start':
          logDebugEvent('DELEGATION', `Delegating to ${event.childAgentSlug}`, { childAgentSlug: event.childAgentSlug });
          break;
        case 'handoff':
          if (event.phase === 'relayed') relayedTurnRef.current = true;
          setHandoffActive(true);
          logDebugEvent('LIFECYCLE', event.phase === 'relayed' ? 'Message relayed to the human agent' : 'Human handoff requested', event);
          break;
        case 'message.done':
          // A relayed turn (human handoff) ends with an empty message.done — no AI bubble.
          if (!(relayedTurnRef.current && !event.fullResponse)) {
            showReplies(finishTurn(turnRef.current, event.fullResponse));
          }
          turnRef.current = EMPTY_TURN;
          setStreamingAgent(null);
          relayedTurnRef.current = false;
          setStreamingBuffer('');
          setStatus('closed');
          logDebugEvent('MESSAGE', 'Turn completed', { fullResponse: event.fullResponse });
          refreshActivityCounts();
          break;
        case 'error': {
          // Attribute the failure to the hop's agent when the backend names it (else unattributed).
          const failedAgent = event.agent ? agentLabel(event.agent) : null;
          setErrorMessage(event.message);
          setErrorAgent(failedAgent);
          setStatus('error');
          logDebugEvent('ERROR', failedAgent ? `${failedAgent}: ${event.message}` : event.message, {
            message: event.message,
            ...(event.agent ? { agent: event.agent } : {}),
            ...(event.hop !== undefined ? { hop: event.hop } : {})
          });
          refreshActivityCounts();
          break;
        }
        case 'connection-error':
          setErrorAgent(null);
          setErrorMessage('Connection to the server was lost or refused.');
          setStatus('error');
          logDebugEvent('ERROR', 'Connection to the server was lost or refused.');
          break;
      }
    });
  }

  // Human handoff: once the conversation exists, listen for the human agent's live events (joined,
  // messages, files, ended) — see backend HandoffEventPublisher / ConversationHandoffController.
  useEffect(() => {
    const id = conversationIdRef.current;
    if (!conversationStarted || !id) return;
    return subscribeHandoffEvents(id, (event) => {
      const at = Date.now();
      if (event.kind === 'requested' || event.kind === 'started') setHandoffActive(true);
      if (event.kind === 'ended' || event.kind === 'failed') setHandoffActive(false);
      const added: ChatMessage[] = event.traces.flatMap((trace, i): ChatMessage[] => {
        const p = trace.payload ?? {};
        const key = `handoff-${at}-${i}`;
        if (event.kind === 'message' || event.kind === 'file') {
          const name = p.humanAgent?.name ?? null;
          if (trace.type === 'visual') return [{ id: key, role: 'human_agent', content: p.file?.filename ?? '', imageUrl: p.image, fileUrl: p.image, agentName: name, at }];
          return [{ id: key, role: 'human_agent', content: p.message ?? '', fileUrl: p.file?.url ?? null, agentName: name, at }];
        }
        return p.message ? [{ id: key, role: 'notice', content: p.message, at }] : [];
      });
      if (added.length) setMessages((prev) => [...prev, ...added]);
      logDebugEvent('LIFECYCLE', `Handoff: ${event.kind}`, event);
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps -- subscribe once per conversation
  }, [conversationStarted]);

  async function handleReturnToAi() {
    const id = conversationIdRef.current;
    if (!id) return;
    try {
      await endHandoff(id);
      setHandoffActive(false);
    } catch (err) {
      setErrorMessage(getErrorMessage(err, 'Could not end the handoff.'));
    }
  }

  // Timeline for rendering: bubbles plus the tool-call/delegation activity already captured in
  // `debugLog`, interleaved by client receive time (presentation only — the SSE handling above is
  // unchanged). Errors render as the dedicated alert below, not as activity rows.
  const activity = debugLog.filter((e) => e.category === 'TOOL_CALL' || e.category === 'DELEGATION' || e.category === 'ROUTING');
  const stream: ({ kind: 'message'; message: ChatMessage } | { kind: 'activity'; entry: DebugLogEntry })[] = [
    ...messages.map((message) => ({ kind: 'message' as const, message })),
    ...activity.map((entry) => ({ kind: 'activity' as const, entry }))
  ].toSorted((a, b) => (a.kind === 'message' ? a.message.at : a.entry.timestamp) - (b.kind === 'message' ? b.message.at : b.entry.timestamp));
  const busy = status === 'connecting' || status === 'open';

  return (
    <div className='bg-card flex h-full flex-col'>
      <ChatWindowHeader
        status={status}
        conversationStarted={conversationStarted}
        conversationId={conversationIdRef.current}
        handoffActive={handoffActive}
        onReturnToAi={handleReturnToAi}
        debugOpen={debugOpen}
        onOpenDebug={() => setDebugOpen(true)}
        debugEventCount={debugLog.length}
      />

      <div className='flex flex-1 flex-col gap-3.5 overflow-auto px-5 py-5'>
        {messages.length === 0 && !streamingBuffer && (
          <div className='text-ink-4 m-auto flex flex-col items-center gap-2 py-10 text-center text-body'>
            <span className='bg-surface-sunken text-ink-3 flex size-10 items-center justify-center rounded-full'>
              <Icons.chat size={20} />
            </span>
            Say something to start the conversation.
          </div>
        )}
        {stream.map((item) =>
          item.kind === 'message' ? (
            <ChatBubble key={item.message.id} message={item.message} />
          ) : (
            <ActivityLine key={item.entry.id} entry={item.entry} />
          )
        )}
        {streamingBuffer && <ChatBubble sender='assistant' content={streamingBuffer} agentName={streamingAgent} streaming />}
        {status === 'connecting' && !streamingBuffer && (
          <div className='text-ink-4 flex items-center gap-2 pl-[38px] text-meta'>
            <Icons.spinner size={14} className='animate-spin' /> Thinking…
          </div>
        )}
        {errorMessage && (
          <div className='bg-danger-soft border-danger-border text-danger-text flex items-start gap-2.5 rounded-lg border px-4 py-3 text-body'>
            <Icons.alertCircle size={17} className='mt-px shrink-0' />
            <span className='min-w-0 break-words'>
              {errorAgent && <span className='font-medium'>{errorAgent}: </span>}
              {errorSummary(errorMessage)}
            </span>
          </div>
        )}
      </div>

      {!conversationStarted && (
        <InitialStatePanel
          open={initialStateOpen}
          onOpenChange={setInitialStateOpen}
          value={initialStateValue}
          onChange={(value) => {
            setInitialStateText(value);
            setInitialStateError(null);
          }}
          onReset={() => {
            setInitialStateText(null);
            setClockPin(EMPTY_CLOCK_PIN);
            setInitialStateError(null);
          }}
          clockPin={clockPin}
          onClockPinChange={(next) => {
            setClockPin(next);
            setInitialStateError(null);
          }}
          error={initialStateError}
          declaredCount={declarations.length}
        />
      )}

      <div className={cn('px-4 py-3', conversationStarted && 'border-border border-t')}>
        <div className='border-border-strong bg-card focus-within:border-primary focus-within:ring-primary-soft flex items-center gap-2 rounded-xl border py-1.5 pr-1.5 pl-3.5 transition-shadow focus-within:ring-4'>
          <input
            ref={inputRef}
            aria-label='Message the agent'
            value={draft}
            onChange={(e) => setDraft(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && !e.shiftKey) {
                e.preventDefault();
                handleSend();
              }
            }}
            placeholder='Message the agent…'
            className='text-ink placeholder:text-ink-5 min-w-0 flex-1 bg-transparent text-sm outline-none'
          />
          <Tooltip title='Send message'>
            <button
              type='button'
              onClick={handleSend}
              aria-label='Send'
              disabled={busy || !draft.trim()}
              className='bg-primary hover:bg-primary-hover text-primary-foreground flex size-8 shrink-0 items-center justify-center rounded-lg transition-colors disabled:opacity-40'
            >
              <Icons.send size={16} />
            </button>
          </Tooltip>
        </div>
      </div>

      <Drawer
        title='Debug events'
        placement='right'
        width={520}
        open={debugOpen}
        onClose={() => setDebugOpen(false)}
        destroyOnHidden
        styles={{ body: { padding: 0, display: 'flex', flexDirection: 'column', overflow: 'hidden' } }}
      >
        <DebugEventsPanel
          log={debugLog}
          categoryFilter={categoryFilter}
          onCategoryFilterChange={setCategoryFilter}
          expandedIds={expandedIds}
          onToggleExpanded={(id) =>
            setExpandedIds((prev) => {
              const next = new Set(prev);
              if (next.has(id)) next.delete(id);
              else next.add(id);
              return next;
            })
          }
          listRef={debugLogListRef}
        />
      </Drawer>
    </div>
  );
}
