// Shared shapes of the live chat (`ChatWindow`) and its section components.

export interface ChatMessage {
  id: string;
  /** `human_agent` / `notice`: human handoff (a human agent's message / a handoff status line). */
  role: 'user' | 'assistant' | 'human_agent' | 'notice';
  content: string;
  /** Assistant rows: the agent that answered this hop (agent routing); human rows: the human agent. */
  agentName?: string | null;
  /** Assistant rows produced by a function (`conversation.started` opening messages): its slug. */
  functionSlug?: string | null;
  imageUrl?: string | null;
  fileUrl?: string | null;
  /** Client receive time — only used to interleave tool/delegation activity rows between bubbles. */
  at: number;
}

export type ConnectionStatus = 'idle' | 'connecting' | 'open' | 'closed' | 'error';

export type DebugEventCategory = 'LIFECYCLE' | 'TOOL_CALL' | 'DELEGATION' | 'ROUTING' | 'MESSAGE' | 'ERROR';

export interface DebugLogEntry {
  id: string;
  timestamp: number;
  category: DebugEventCategory;
  summary: string;
  payload?: unknown;
}
