package com.platform.api.controller;

import com.platform.application.handoff.HandoffInboundWebhookService;
import com.platform.application.handoff.HandoffInboundWebhookService.InboundResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Voiceflow's {@code POST /handoff/webhook/custom}: the customer's handoff service delivers human
 * agent events. Its own stateless, CSRF-free filter chain ({@code HandoffWebhookSecurityConfig});
 * authenticated per integration by {@code Authorization: Bearer <inbound secret>} or Voiceflow's
 * {@code X-Signature} / {@code X-Signature-Timestamp} HMAC — see {@link HandoffInboundWebhookService}.
 */
@RestController
@Tag(name = "Human handoff")
public class HandoffWebhookController {

    private final HandoffInboundWebhookService service;

    public HandoffWebhookController(HandoffInboundWebhookService service) {
        this.service = service;
    }

    @Operation(summary = "Inbound human-agent events (Voiceflow custom handoff)",
            description = "Body {projectId, events:[{id, conversationId, timestamp, type, agent, text, file, message}]}; "
                    + "types agent.joined, message.received, file.received (file.url required), conversation.ended. "
                    + "200 {success:true} · 400 invalid · 401 bad credentials · 404 unknown project/conversation. "
                    + "Idempotent by event id.")
    @PostMapping(path = "/handoff/webhook/custom", consumes = MediaType.ALL_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> receive(
            @RequestBody(required = false) String body,
            @RequestHeader(name = "Authorization", required = false) String authorization,
            @RequestHeader(name = "X-Signature", required = false) String signature,
            @RequestHeader(name = "X-Signature-Timestamp", required = false) String signatureTimestamp) {
        InboundResult result = service.handle(body, authorization, signature, signatureTimestamp);
        return ResponseEntity.status(result.status()).body(result.body());
    }
}
