package com.platform.langchain4j.discovery;

import com.platform.domain.Provider;

import java.util.List;

/**
 * Calls a provider's own list-models API with a candidate credential (contract v2 §1
 * verify-credentials / discover). Pure HTTP/SDK: no persistence, no secret resolution. The caller
 * passes an already-resolved key and gets back raw model ids, which {@code platform-application}
 * enriches from its capabilities registry.
 *
 * <ul>
 *   <li>OPENAI: {@code GET {baseUrl|https://api.openai.com/v1}/models}, Bearer.
 *   <li>ANTHROPIC: {@code GET {baseUrl|https://api.anthropic.com/v1}/models}, {@code x-api-key} +
 *       {@code anthropic-version}, paginated via {@code after_id}.
 *   <li>AZURE_OPENAI: {@code GET {endpoint}/openai/deployments?api-version=2022-12-01}, {@code api-key}.
 *       Deployment listing exists only on that data-plane api-version, and newer resources may
 *       answer 404. That is still a valid key, so the result is ok with an empty list, and the
 *       wizard lets the user type deployment names.
 *   <li>BEDROCK: AWS SDK {@code ListFoundationModels} in the connection's region. The credential is
 *       the JSON blob {@code {"accessKeyId","secretAccessKey"[,"region"]}}.
 *   <li>OPENAI_COMPATIBLE / OLLAMA: {@code GET {baseUrl}/models}, Bearer when a key is set. The
 *       GitHub Models preset lists from {@code https://models.github.ai/catalog/models}.
 *   <li>MISTRAL_AI: {@code GET https://api.mistral.ai/v1/models} (OpenAI-shaped).
 *   <li>HUGGING_FACE: {@code GET https://router.huggingface.co/v1/models} (OpenAI-shaped).
 *   <li>GOOGLE_AI_GEMINI: {@code GET https://generativelanguage.googleapis.com/v1beta/models},
 *       {@code x-goog-api-key}. Models offering {@code embedContent} are reported as EMBEDDING.
 *   <li>WATSONX: the key is verified by exchanging it at IBM Cloud IAM; models come from the
 *       public {@code {baseUrl}/ml/v1/foundation_model_specs}.
 *   <li>VERTEX_AI: no simple list-models API for publisher models. The credential (service-account
 *       JSON, or Application Default Credentials when blank) is verified by minting a token and
 *       listing the project's endpoints in that location. The result is ok with an EMPTY model list,
 *       and the caller supplies the curated list from its capabilities registry.
 * </ul>
 */
public interface ModelDiscoveryClient {

    DiscoveryResult listModels(DiscoveryRequest request);

    /**
     * @param baseUrl      OpenAI-compatible base (…/v1), Azure resource endpoint, watsonx regional URL;
     *                     optional override elsewhere
     * @param region       Bedrock region / Vertex location
     * @param cloudProject GCP project id (Vertex) or watsonx project id
     * @param preset       catalog preset of an OpenAI-compatible provider (e.g. {@code GITHUB_MODELS},
     *                     whose model list lives at a different URL than {@code /models}), else null
     */
    record DiscoveryRequest(Provider provider, String apiKey, String baseUrl, String apiVersion, String region,
                            String cloudProject, String preset) {
    }

    /**
     * @param id              model id as the provider names it (Azure: the deployment name)
     * @param providerKind    a kind the provider itself reports ({@code EMBEDDING} for Bedrock embedding
     *                        models), else null — the registry decides
     * @param underlyingModel Azure: the base model behind a deployment (for registry enrichment), else null
     */
    record DiscoveredModel(String id, String providerKind, String underlyingModel) {
    }

    /**
     * @param ok         the credential was accepted
     * @param httpStatus provider status code when it answered with one (401, 403, ...), else null
     * @param message    short human copy: "Key accepted", "401 invalid key", "Could not reach api.example.com"
     */
    record DiscoveryResult(boolean ok, Integer httpStatus, String message, long latencyMs, List<DiscoveredModel> models) {
    }
}
