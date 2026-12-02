package com.platform.application.modelconnection;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Wire shapes of the language-model connection API (docs/integrations-contract.md v2 §1). Plain
 * records so {@code platform-api} can bind them directly without seeing persistence types.
 */
public final class ModelConnectionDtos {

    private ModelConnectionDtos() {
    }

    // ---- credentials: verify / discover -------------------------------------------------------

    /**
     * Step 1 of the wizard. Exactly one source of the key is used, in this order: a pasted
     * {@code secretValue}; then {@code credentialRef} resolved in {@code environmentId} (default:
     * the project's default environment); then, when {@code connectionId} names a saved connection
     * still on the legacy key path, its stored key.
     */
    public record CredentialsRequest(String provider, String credentialRef, String secretValue, String baseUrl,
                                     String apiVersion, String region, String cloudProject, UUID environmentId,
                                     UUID connectionId) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record VerifyResult(boolean ok, String keyHint, String message, Integer httpStatus, Long latencyMs,
                               Integer modelCount) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    /** {@code suggested}: true on the wizard's recommended default chat / embedding model, else omitted. */
    public record DiscoveredModel(String id, String kind, Integer contextTokens, Integer dimensions, Boolean suggested) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DiscoverResult(int total, List<DiscoveredModel> models, String message) {
    }

    // ---- connection payload ---------------------------------------------------------------------

    /** {@code kind} is optional: the wizard echoes what discover returned; else the registry decides. */
    public record ModelSelection(String id, Boolean enabled, String role, String kind) {

        public boolean isEnabled() {
            return enabled == null || enabled;
        }
    }

    /**
     * Per-request limits. {@code promptCache} is optional (absent / null = caching off, the
     * default); see docs/prompt-caching.md.
     */
    public record Limits(Integer maxOutputTokens, Integer timeoutSeconds, Integer retries,
                         @JsonInclude(JsonInclude.Include.NON_NULL) PromptCache promptCache) {
    }

    /**
     * Prompt caching for the connection's models: {@code enabled} (default false) and {@code ttl}
     * ({@code "5m"} default, or {@code "1h"}; only providers with a TTL option use it).
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PromptCache(Boolean enabled, String ttl) {

        public boolean isEnabled() {
            return Boolean.TRUE.equals(enabled);
        }
    }

    public record Fallback(UUID modelConfigId) {
    }

    public record EnvironmentSelection(UUID environmentId, Boolean enabled) {
    }

    /**
     * POST/PUT body (contract §1 "Payload"), plus the per-provider connection fields (see
     * {@code GET /api/v1/model-connections/catalog/{provider}/fields}): {@code baseUrl}
     * (OpenAI-compatible / preset / Ollama / HF base URL, Azure resource endpoint, watsonx region
     * URL), {@code apiVersion} (Azure), {@code region} (Bedrock region / Vertex location) and
     * {@code cloudProject} (GCP project id for Vertex, watsonx project id). A pasted {@code secretValue} is saved as the environment secret
     * {@code credentialRef} names in every enabled environment, inside the same transaction.
     */
    public record ConnectionPayload(String provider, String name, String credentialRef, String secretValue,
                                    String baseUrl, String apiVersion, String region, String cloudProject,
                                    List<ModelSelection> models,
                                    Limits limits, Fallback fallback, List<EnvironmentSelection> environments,
                                    String testRunId) {
    }

    // ---- draft test -------------------------------------------------------------------------------

    /**
     * {@code {…payload, prompt, asAgentId}}. Optional extras: {@code environmentId} (where
     * {@code credentialRef} is resolved; defaults to the agent's environment) and
     * {@code connectionId} (editing a saved connection: reuse its legacy key, record its last test).
     */
    public record DraftTestRequest(String provider, String name, String credentialRef, String secretValue,
                                   String baseUrl, String apiVersion, String region, String cloudProject,
                                   List<ModelSelection> models, Limits limits, Fallback fallback,
                                   List<EnvironmentSelection> environments, String prompt, UUID asAgentId,
                                   UUID environmentId, UUID connectionId) {

        public ConnectionPayload toPayload() {
            return new ConnectionPayload(provider, name, credentialRef, secretValue, baseUrl, apiVersion, region,
                    cloudProject, models, limits, fallback, environments, null);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ToolCallView(String name, String argsPreview, Boolean validArguments) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Reply(String modelId, boolean isDefault, Long latencyMs, Long firstTokenMs, Integer inputTokens,
                        Integer outputTokens, List<ToolCallView> toolCalls, String text, String error) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Check(String key, String label, boolean ok, String detail) {
    }

    /**
     * {@code estimatedCostUsd} is from the registry's list prices (approximate, always flagged so by
     * {@code costIsApproximate}); null when no tested model has a known price.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DraftTestResult(String testRunId, boolean passed, int checksPassed, int checksTotal,
                                  Double estimatedCostUsd, boolean costIsApproximate, String environmentName,
                                  String toolExecution, List<Reply> replies, List<Check> checks) {
    }

    // ---- read model -------------------------------------------------------------------------------

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ConnectionModelView(UUID modelConfigId, String id, String kind, boolean enabled,
                                      @JsonInclude(JsonInclude.Include.ALWAYS) String role,
                                      Integer contextTokens, Integer dimensions) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EnvironmentView(UUID environmentId, String envName, boolean enabled, String credentialStatus,
                                  String problem, String keyHint) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LastTestView(String status, Instant at, String failedEnvironment) {
    }

    /**
     * {@code credentialMode} is one of:
     * <ul>
     *   <li>{@code SECRET_REF}: credentialRef, resolved per environment;</li>
     *   <li>{@code LEGACY_API_KEY}: a migration-wrapped connection still using its org-scoped
     *       {@code api_keys} row until it's edited with a credentialRef;</li>
     *   <li>{@code NONE}: no credential, as with an Ollama / OpenAI-compatible endpoint without auth.</li>
     * </ul>
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ConnectionView(UUID id, UUID projectId, String provider, String name, String credentialRef,
                                 String credentialMode, String baseUrl, String apiVersion, String region,
                                 String cloudProject,
                                 List<ConnectionModelView> models, Limits limits, Fallback fallback,
                                 List<EnvironmentView> environments, LastTestView lastTest, Instant createdAt,
                                 Instant updatedAt) {
    }

    /**
     * One project-default role a connection's delete vacates, and the model that takes it over
     * (all ids null when no healthy, kind-matching model qualifies: the role is left unset).
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record RoleSuccessor(String role, UUID modelConfigId, String modelId, UUID connectionId,
                                String connectionName, String provider) {
    }

    /** {@code GET /model-connections/{id}/delete-impact}: empty {@code roles} = no default changes. */
    public record DeleteImpact(List<RoleSuccessor> roles) {
    }

    // ---- per-provider wizard fields --------------------------------------------------------------

    /** Same shape as the vector-database fields endpoint: {@code type} is text | url | select | number. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record FieldSpec(String key, String label, String type, boolean required, String placeholder, String help,
                            List<String> options) {
    }
}
