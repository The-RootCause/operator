package com.platform.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.apikey.RuntimeApiKeyPrincipal;
import com.platform.application.compat.VoiceflowCompatService;
import com.platform.application.compat.VoiceflowTrace;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * A Voiceflow-compatible "interact" endpoint: an existing Voiceflow customer can switch to this
 * platform by changing only their client's configured base URL from
 * {@code https://general-runtime.voiceflow.com} to this host — the path suffix below, headers, and
 * request/response bodies deliberately match Voiceflow's real, currently-live general-runtime
 * "Dialog Manager" API byte-for-byte for the common {@code launch}/{@code text} path. Verified
 * against Voiceflow's own real example code
 * ({@code github.com/voiceflow/api-examples/blob/master/nodeJS/index.js}) and their docs
 * ({@code docs.voiceflow.com/reference/stateinteract-1}), not guessed. This is NOT the newer
 * {@code /v1/stable/conversation} API (different field names throughout) — see
 * {@link VoiceflowCompatService}'s class javadoc for the full contract rationale and for exactly
 * how this platform's domain model (multi-agent environments, git-branch-named environments
 * instead of a fixed production/development alias) is reconciled with Voiceflow's assumptions.
 *
 * <p>Naming note: this is deliberately called a "Runtime" / interact API in all of this project's
 * own UI/docs, never "Voiceflow API" — "Voiceflow-compatible" is a true technical description of
 * this endpoint's wire contract, not a claim to Voiceflow's product name.
 */
@RestController
@Tag(name = "Runtime Interact (Voiceflow-compatible)",
        description = "Drop-in compatible with Voiceflow's general-runtime interact API for the launch/text path")
public class VoiceflowCompatConversationController {

    private final VoiceflowCompatService voiceflowCompatService;

    public VoiceflowCompatConversationController(VoiceflowCompatService voiceflowCompatService) {
        this.voiceflowCompatService = voiceflowCompatService;
    }

    /** {@code request} sub-object of the request body — {@code payload} is polymorphic (a plain
     * string for {@code "text"}, an object for other types), so it's read as a raw {@link JsonNode}
     * and coerced in {@link #interact} rather than typed here. */
    public record InteractAction(String type, JsonNode payload) {
    }

    /** Root request body, matching Voiceflow's real schema. Of {@code state}, only
     * {@code state.variables} ({@code {key: jsonValue}}) is interpreted: it seeds the conversation's
     * {@code {{state.*}}} values when this request creates the user's session, and is merged into
     * the existing session's state (before the turn runs) otherwise — Voiceflow's "update the user's
     * variables" behavior. Validated like the platform API's start {@code state} (identifier keys,
     * declared types, ≤ 100 keys / 64 KB; {@code null} removes a key); bad input is a 400 with
     * {@code field: "state.variables[.key]"}. The rest of {@code state} ({@code stack}/
     * {@code storage}) and {@code config} are accepted and ignored, so an unmodified Voiceflow client
     * keeps working. */
    public record InteractRequestBody(InteractAction request, JsonNode state, JsonNode config) {
    }

    @Operation(
            summary = "Voiceflow-compatible interact endpoint",
            description = """
                    Mirrors Voiceflow's real general-runtime `POST /state/user/{userID}/interact` contract \
                    so an existing Voiceflow client works by changing only its base URL.

                    Auth: `Authorization: <runtime API key>` (no `Bearer` prefix — matches Voiceflow's own \
                    scheme exactly). The key's own project is used for every lookup below; there is no \
                    projectID field anywhere in this endpoint, by design — a key can only ever act on the \
                    project it was issued for.

                    `versionID` header: matched against this platform's Environment.branchName (e.g. `main`). \
                    Voiceflow's own `production`/`development` aliases have no special meaning here — whatever \
                    string is sent is looked up literally. If omitted, falls back to the project's default \
                    environment (a deliberate deviation from Voiceflow's own "defaults to production" behavior, \
                    since this platform's environments are named by git branch rather than a fixed alias).

                    `agentId` query parameter: a **non-Voiceflow extension**. This platform supports multiple \
                    agents per environment; if the resolved environment has exactly one, it's used automatically \
                    and this parameter can be omitted (the common case, requiring zero client changes). \
                    Otherwise it must be passed explicitly to disambiguate.

                    `state.variables` (`{ "state": { "variables": { "name": "Ada" } } }`): seeds the \
                    conversation's `{{state.*}}` values when this request creates the user's session \
                    (over declared defaults), otherwise merges into the existing session's state before the \
                    turn runs; `null` removes a key. Keys must be identifiers, declared keys must match their \
                    declared type, at most 100 keys / 64 KB per request — else 400 with `field`. Other \
                    `state` members and `config` are ignored.

                    Only `request.type` `"launch"` and `"text"` are supported in this pass; \
                    intent/event/action/file/no-reply/end requests return 400. The response is always a bare \
                    JSON array of trace objects (never wrapped in `{"traces": [...]}`), limited to \
                    `text`/`debug`/`end` trace types — never speak/visual/choice/cardV2/carousel/etc.

                    Traffic-split routing: if an admin-configured traffic-split rule is enabled on the \
                    resolved environment, a deterministic (stable per `userId`) percentage of requests are \
                    transparently served from the rule's target environment instead — this happens before \
                    agent resolution, so a rerouted request may hit a different agent entirely. This is \
                    invisible to the caller; there is no field in the request/response to opt out per call.""")
    @PostMapping("/state/user/{userId}/interact")
    public List<VoiceflowTrace> interact(
            @Parameter(description = "Voiceflow's conversation-owning user id — this platform's conversation "
                    + "principal id; a conversation is auto-created on first use for a given (agent, userId) pair")
            @PathVariable String userId,
            @Parameter(description = "Matched against Environment.branchName; falls back to the project's "
                    + "default environment if omitted")
            @RequestHeader(value = "versionID", required = false) String versionId,
            @Parameter(description = "Non-Voiceflow extension: explicit agent id, required only when the "
                    + "resolved environment has more than one top-level agent")
            @RequestParam(value = "agentId", required = false) UUID agentId,
            @RequestBody InteractRequestBody body,
            Authentication authentication) {
        RuntimeApiKeyPrincipal principal = (RuntimeApiKeyPrincipal) authentication.getPrincipal();

        String actionType = body.request() != null ? body.request().type() : null;
        String textPayload = extractTextPayload(body.request());

        JsonNode stateVariables = body.state() == null ? null : body.state().get("variables");
        return voiceflowCompatService.interact(
                principal.projectId(), versionId, agentId, userId, actionType, textPayload, stateVariables);
    }

    private static String extractTextPayload(InteractAction action) {
        if (action == null || action.payload() == null || action.payload().isNull()) {
            return null;
        }
        JsonNode payload = action.payload();
        return payload.isTextual() ? payload.asText() : payload.toString();
    }
}
