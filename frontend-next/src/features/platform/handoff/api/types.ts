// Mirrors backend `HandoffIntegrationSummary`, `HandoffIntegrationController.IssuedResponse`,
// `HandoffIntegrationTester.TestResult`, `HumanHandoffAgentSettingsService.AgentHandoffSettings`
// and `ConversationHandoffController.HandoffState` (platform-application / platform-api handoff).

export interface HandoffIntegration {
  id: string;
  projectId: string;
  name: string;
  baseUrl: string;
  /** The bearer token itself is write-only. */
  bearerTokenSet: boolean;
  /** First characters of the inbound secret (`hsk_…`), for recognising it. */
  inboundSecretPrefix: string;
  defaultQueueId: string | null;
  enabled: boolean;
  /** Where the handoff service POSTs agent events (`/handoff/webhook/custom`). */
  webhookUrl: string;
  createdAt: string;
  updatedAt: string;
}

export interface IssuedHandoffIntegration {
  integration: HandoffIntegration;
  /** Shown exactly once (create / rotate). */
  inboundSecret: string;
}

export interface HandoffIntegrationInput {
  name?: string;
  baseUrl?: string;
  /** On update: omitted keeps it, `''` clears it. */
  bearerToken?: string;
  defaultQueueId?: string;
  enabled?: boolean;
}

export interface HandoffTestResult {
  ok: boolean;
  step: 'create' | 'end';
  status: number | null;
  latencyMs: number;
  attempts: number;
  conversationId: string | null;
  message: string | null;
  error: string | null;
}

export interface AgentHandoffSettings {
  agentId: string;
  allowHumanHandoff: boolean;
  integrationEnabled: boolean;
}

export interface HandoffView {
  id: string;
  conversationId: string;
  integrationId: string | null;
  externalConversationId: string | null;
  status: 'REQUESTED' | 'ACTIVE' | 'ENDED' | 'FAILED';
  triggerSource: 'ACTION' | 'TOOL';
  queueId: string | null;
  reason: string | null;
  summary: string | null;
  agent: { id: string | null; name: string | null; avatarUrl: string | null } | null;
  endReason: string | null;
  lastError: string | null;
  requestedAt: string;
  startedAt: string | null;
  endedAt: string | null;
}

export interface HandoffState {
  conversationId: string;
  handedOver: boolean;
  current: HandoffView | null;
  history: HandoffView[];
}
