package com.platform.application.runtime;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List; import java.util.Map; import java.util.UUID;
public interface HandoffPort {
  /** Context of the V4 session driving the call (null fields allowed for native chat). */
  record SessionContext(UUID projectId, UUID environmentId, UUID sessionId, String userId, String channel, String versionId) {}
  /** Thrown when the project has no enabled handoff integration → HTTP 400 {errorCode:"handoff_not_configured"}. */
  class HandoffNotConfiguredException extends RuntimeException { public HandoffNotConfiguredException(String m){super(m);} }
  boolean isConfigured(UUID projectId);
  /** True while a handoff is REQUESTED or ACTIVE for this conversation: the AI must not answer. */
  boolean isHandedOver(UUID conversationId);
  /** User text/files during an active handoff → relayed to the human service. Returns V4 traces to emit (e.g. an ack, or a debug trace on failure). */
  List<Map<String, Object>> relayUserInput(UUID conversationId, String turnId, String text, List<RuntimeFileRef> files, SessionContext ctx);
  /** A `live-agent-handoff` action (payload types message | file_upload | continue_conversation | return_to_voiceflow), or a request to start a handoff. Returns V4 traces. */
  List<Map<String, Object>> handleAction(UUID conversationId, String turnId, JsonNode payload, SessionContext ctx);
  /** Start a handoff (from the request_human_handoff tool or an explicit trigger). Returns V4 traces (e.g. the service's "Connecting you…" message). */
  List<Map<String, Object>> startHandoff(UUID conversationId, String reason, String summary, SessionContext ctx);
}
