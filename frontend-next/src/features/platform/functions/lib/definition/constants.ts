// Editor constants: id patterns, step / trigger / param type lists and their labels.
import type { FunctionParamType, FunctionStepType, FunctionTriggerType } from '@/types/platform';

export const SLUG_RE = /^[a-z0-9][a-z0-9-]{0,62}$/;
export const STEP_ID_RE = /^[A-Za-z_][A-Za-z0-9_-]{0,62}$/;

export const STEP_TYPES: FunctionStepType[] = [
  'llm',
  'if',
  'switch',
  'transform',
  'set_state',
  'call_tool',
  'webhook',
  'end'
];

export const STEP_TYPE_LABEL: Record<FunctionStepType, string> = {
  llm: 'LLM',
  if: 'If',
  switch: 'Switch',
  transform: 'Transform',
  set_state: 'Set state',
  call_tool: 'Call tool',
  webhook: 'Webhook',
  end: 'End'
};

export const STEP_TYPE_HINT: Record<FunctionStepType, string> = {
  llm: 'Call a model config, optionally with structured (JSON Schema) output',
  if: 'Branch on a JSONata condition',
  switch: 'Pick the first matching case',
  transform: 'Compute a value with a JSONata expression',
  set_state: "Merge values into the transcript's state",
  call_tool: 'Run an environment tool',
  webhook: 'Send an outbound HTTP request',
  end: 'Finish the run and return its output'
};

export const TRIGGER_TYPES: FunctionTriggerType[] = [
  'conversation.started',
  'turn.started',
  'transcript.ended',
  'transcript.timeout',
  'handoff.ended'
];

export const TRIGGER_LABEL: Record<FunctionTriggerType, string> = {
  'conversation.started': 'Conversation started',
  'turn.started': 'Turn started',
  'transcript.ended': 'Transcript ended',
  'transcript.timeout': 'Transcript timed out',
  'handoff.ended': 'Handoff ended'
};

/**
 * Triggers that run synchronously inline with the chat (the rest run async after the event,
 * docs/functions.md), with the note the editor shows under a configured one.
 */
export const SYNC_TRIGGER_NOTE: Partial<Record<FunctionTriggerType, string>> = {
  'conversation.started':
    'Runs synchronously once when a conversation is created, in slug order. The output (a string, or { message }) becomes the first assistant message of the conversation.',
  'turn.started':
    'Runs synchronously before the model answers each user message (its first model call, at most once per turn). All turn.started functions share one timeout (platform.functions.turn-started-timeout, default 5 s) and fail open. Return { variables: { … } } to merge values into conversation state before the model call. A false `when` guard records no run.'
};

export const PARAM_TYPES: FunctionParamType[] = [
  'string',
  'number',
  'integer',
  'boolean',
  'object',
  'array'
];

export const HTTP_METHODS = ['POST', 'PUT', 'PATCH', 'GET', 'DELETE'] as const;
