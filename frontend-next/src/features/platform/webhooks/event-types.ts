import type { WebhookEventType } from '@/types/platform';

// Human labels for the wire event-type strings — shared between the create form's checkbox group
// and the list table's tags. All five are selectable even though only three are currently fired by
// real backend code.
export const WEBHOOK_EVENT_TYPE_LABELS: Record<WebhookEventType, string> = {
  'conversation.started': 'Conversation started',
  'conversation.ended': 'Conversation ended',
  'message.received': 'Message received (user)',
  'message.sent': 'Message sent (agent)',
  'tool.called': 'Tool called',
  'runtime.session.start': 'Runtime session started (V4)',
  'runtime.session.end': 'Runtime session ended (V4)',
  'conversation.handoff.requested': 'Human handoff requested',
  'conversation.handoff.started': 'Human agent joined',
  'conversation.handoff.ended': 'Human handoff ended'
};

export const WEBHOOK_EVENT_TYPE_OPTIONS = (
  Object.keys(WEBHOOK_EVENT_TYPE_LABELS) as WebhookEventType[]
).map((value) => ({
  value,
  label: WEBHOOK_EVENT_TYPE_LABELS[value]
}));

export function webhookEventTypeLabel(eventType: string): string {
  return WEBHOOK_EVENT_TYPE_LABELS[eventType as WebhookEventType] ?? eventType;
}
