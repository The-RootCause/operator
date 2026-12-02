package com.platform.langchain4j.discovery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.GoogleCredentials;
import com.platform.domain.Provider;
import com.platform.langchain4j.util.NetworkErrors;
import com.platform.langchain4j.util.OllamaUrls;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrock.BedrockClient;
import software.amazon.awssdk.services.bedrock.model.FoundationModelSummary;
import software.amazon.awssdk.services.bedrock.model.ListFoundationModelsResponse;
import software.amazon.awssdk.services.bedrock.model.ModelModality;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** See {@link ModelDiscoveryClient} for per-provider endpoints. */
@Component
public class ModelDiscoveryClientImpl implements ModelDiscoveryClient {

    private static final Logger log = LoggerFactory.getLogger(ModelDiscoveryClientImpl.class);

    static final String OPENAI_DEFAULT_BASE = "https://api.openai.com/v1";
    static final String ANTHROPIC_DEFAULT_BASE = "https://api.anthropic.com/v1";
    static final String OLLAMA_DEFAULT_BASE = "http://localhost:11434/v1";
    static final String AZURE_DEPLOYMENTS_API_VERSION = "2022-12-01";
    static final String MISTRAL_DEFAULT_BASE = "https://api.mistral.ai/v1";
    static final String HUGGING_FACE_DEFAULT_BASE = "https://router.huggingface.co/v1";
    static final String GOOGLE_AI_DEFAULT_BASE = "https://generativelanguage.googleapis.com/v1beta";
    static final String WATSONX_DEFAULT_BASE = "https://us-south.ml.cloud.ibm.com";
    static final String GITHUB_MODELS_CATALOG = "https://models.github.ai/catalog/models";
    /** Overridable for tests (IAM token exchange for watsonx keys). */
    String ibmIamTokenUrl = "https://iam.cloud.ibm.com/identity/token";
    private static final int ANTHROPIC_MAX_PAGES = 10;

    private final HttpClient http;
    private final ObjectMapper json = new ObjectMapper();
    private final Duration requestTimeout;

    public ModelDiscoveryClientImpl() {
        this(Duration.ofSeconds(20));
    }

    ModelDiscoveryClientImpl(Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL).build();
    }

    @Override
    public DiscoveryResult listModels(DiscoveryRequest request) {
        long started = System.nanoTime();
        try {
            List<DiscoveredModel> models = switch (request.provider()) {
                case OPENAI -> openAiStyle(base(request.baseUrl(), OPENAI_DEFAULT_BASE), bearer(request.apiKey()));
                case OPENAI_COMPATIBLE -> "GITHUB_MODELS".equals(request.preset())
                        ? githubModels(bearer(request.apiKey()))
                        : openAiStyle(requireBase(request.baseUrl(), "OpenAI-compatible"), bearer(request.apiKey()));
                case MISTRAL_AI -> openAiStyle(base(request.baseUrl(), MISTRAL_DEFAULT_BASE), bearer(request.apiKey()));
                case HUGGING_FACE -> openAiStyle(base(request.baseUrl(), HUGGING_FACE_DEFAULT_BASE), bearer(request.apiKey()));
                case GOOGLE_AI_GEMINI -> googleAi(base(request.baseUrl(), GOOGLE_AI_DEFAULT_BASE), request.apiKey());
                case WATSONX -> watsonx(base(request.baseUrl(), WATSONX_DEFAULT_BASE), request.apiKey());
                case VERTEX_AI -> vertex(request.apiKey(), request.cloudProject(), request.region());
                case OLLAMA -> openAiStyle(OllamaUrls.openAiBase(request.baseUrl()), bearer(request.apiKey()));
                case ANTHROPIC -> anthropic(base(request.baseUrl(), ANTHROPIC_DEFAULT_BASE), request.apiKey());
                case AZURE_OPENAI -> azure(requireBase(request.baseUrl(), "Azure OpenAI"), request.apiKey());
                case BEDROCK -> bedrock(request.apiKey(), request.region());
            };
            return new DiscoveryResult(true, 200, "Key accepted", elapsed(started), models);
        } catch (ProviderHttpException e) {
            return new DiscoveryResult(false, e.status, e.getMessage(), elapsed(started), List.of());
        } catch (IllegalArgumentException e) {
            return new DiscoveryResult(false, null, e.getMessage(), elapsed(started), List.of());
        } catch (HttpTimeoutException e) {
            return new DiscoveryResult(false, null, "Timed out waiting for the provider", elapsed(started), List.of());
        } catch (ConnectException e) {
            return new DiscoveryResult(false, null, "Could not reach " + hostOf(request), elapsed(started), List.of());
        } catch (AwsServiceException e) {
            int status = e.statusCode();
            String message = status == 403 || status == 401 ? status + " invalid credentials" : "AWS error " + status;
            return new DiscoveryResult(false, status, message, elapsed(started), List.of());
        } catch (SdkClientException e) {
            log.warn("Bedrock discovery client error: {}", e.toString());
            return new DiscoveryResult(false, null, "Could not reach Amazon Bedrock", elapsed(started), List.of());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new DiscoveryResult(false, null, "Interrupted", elapsed(started), List.of());
        } catch (Exception e) {
            // Never echo raw exception text (may carry URLs with credentials, internal hosts).
            log.warn("Model discovery against {} failed: {}", request.provider(), e.toString());
            return new DiscoveryResult(false, null, NetworkErrors.describe(e)
                    .orElse("Could not list models: the server answered with something unexpected"), elapsed(started), List.of());
        }
    }

    private List<DiscoveredModel> openAiStyle(String base, Map<String, String> headers) throws Exception {
        JsonNode body = get(base + "/models", headers);
        List<DiscoveredModel> out = new ArrayList<>();
        for (JsonNode m : body.path("data")) {
            if (m.hasNonNull("id")) {
                out.add(new DiscoveredModel(m.get("id").asText(), null, null));
            }
        }
        // Ollama's native /api/tags shape, in case the base URL points at the Ollama root.
        for (JsonNode m : body.path("models")) {
            String id = m.path("name").asText(m.path("model").asText(null));
            if (id != null) {
                out.add(new DiscoveredModel(id, null, null));
            }
        }
        return out;
    }

    private List<DiscoveredModel> githubModels(Map<String, String> headers) throws Exception {
        JsonNode body = get(GITHUB_MODELS_CATALOG, headers);
        List<DiscoveredModel> out = new ArrayList<>();
        for (JsonNode m : body.isArray() ? body : body.path("data")) {
            String id = m.path("id").asText(null);
            if (id != null) {
                boolean embedding = m.path("supported_output_modalities").toString().contains("embedding")
                        || id.contains("embedding");
                out.add(new DiscoveredModel(id, embedding ? "EMBEDDING" : null, id.substring(id.indexOf('/') + 1)));
            }
        }
        return out;
    }

    private List<DiscoveredModel> googleAi(String base, String apiKey) throws Exception {
        List<DiscoveredModel> out = new ArrayList<>();
        String pageToken = null;
        for (int page = 0; page < 10; page++) {
            String url = base + "/models?pageSize=1000" + (pageToken == null ? "" : "&pageToken=" + URLEncoder.encode(pageToken, StandardCharsets.UTF_8));
            JsonNode body;
            try {
                body = get(url, Map.of("x-goog-api-key", nullToEmpty(apiKey)));
            } catch (ProviderHttpException e) {
                // Google answers 400 API_KEY_INVALID (not 401) for a bad key.
                throw e.status == 400 ? new ProviderHttpException(401, describeStatus(401)) : e;
            }
            for (JsonNode m : body.path("models")) {
                String name = m.path("name").asText("");
                String id = name.startsWith("models/") ? name.substring("models/".length()) : name;
                boolean embedding = m.path("supportedGenerationMethods").toString().contains("embedContent");
                boolean generates = m.path("supportedGenerationMethods").toString().contains("generateContent");
                if (!id.isBlank() && (embedding || generates)) {
                    out.add(new DiscoveredModel(id, embedding && !generates ? "EMBEDDING" : null, null));
                }
            }
            pageToken = body.path("nextPageToken").asText(null);
            if (pageToken == null || pageToken.isBlank()) {
                break;
            }
        }
        return out;
    }

    private List<DiscoveredModel> watsonx(String base, String apiKey) throws Exception {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("watsonx needs an IBM Cloud API key");
        }
        // 1. Verify the key: IAM API-key → bearer token exchange (400 = invalid key).
        HttpRequest iam = HttpRequest.newBuilder(URI.create(ibmIamTokenUrl)).timeout(requestTimeout)
                .header("Content-Type", "application/x-www-form-urlencoded").header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=urn%3Aibm%3Aparams%3Aoauth%3Agrant-type%3Aapikey&apikey="
                        + URLEncoder.encode(apiKey, StandardCharsets.UTF_8)))
                .build();
        HttpResponse<String> token = http.send(iam, HttpResponse.BodyHandlers.ofString());
        if (token.statusCode() / 100 != 2) {
            int status = token.statusCode() == 400 ? 401 : token.statusCode();
            throw new ProviderHttpException(status, describeStatus(status));
        }
        // 2. Model specs are public per region.
        JsonNode body = get(base + "/ml/v1/foundation_model_specs?version=2024-05-01&limit=200", Map.of());
        List<DiscoveredModel> out = new ArrayList<>();
        for (JsonNode m : body.path("resources")) {
            String id = m.path("model_id").asText(null);
            if (id == null) {
                continue;
            }
            String functions = m.path("functions").toString();
            boolean embedding = functions.contains("embedding");
            boolean chat = functions.contains("text_chat") || functions.contains("text_generation");
            if (embedding || chat) {
                out.add(new DiscoveredModel(id, embedding ? "EMBEDDING" : null, null));
            }
        }
        return out;
    }

    private List<DiscoveredModel> vertex(String serviceAccountJson, String project, String location) throws Exception {
        if (project == null || project.isBlank()) {
            throw new IllegalArgumentException("Vertex AI needs a GCP project id");
        }
        String loc = location == null || location.isBlank() ? "us-central1" : location;
        GoogleCredentials credentials;
        try {
            credentials = serviceAccountJson == null || serviceAccountJson.isBlank()
                    ? GoogleCredentials.getApplicationDefault()
                    : GoogleCredentials.fromStream(
                            new ByteArrayInputStream(serviceAccountJson.getBytes(StandardCharsets.UTF_8)));
            credentials = credentials.createScoped("https://www.googleapis.com/auth/cloud-platform");
            credentials.refreshIfExpired();
        } catch (IOException e) {
            String message = serviceAccountJson == null || serviceAccountJson.isBlank()
                    ? "No Application Default Credentials on the server: add a service-account JSON secret"
                    : "Service-account key rejected by Google";
            throw new ProviderHttpException(401, message);
        }
        String accessToken = credentials.getAccessToken() == null ? "" : credentials.getAccessToken().getTokenValue();
        get("https://" + loc + "-aiplatform.googleapis.com/v1/projects/" + URLEncoder.encode(project, StandardCharsets.UTF_8)
                + "/locations/" + loc + "/endpoints?pageSize=1", Map.of("Authorization", "Bearer " + accessToken));
        return List.of(); // curated list supplied by the caller (see interface javadoc)
    }

    private List<DiscoveredModel> anthropic(String base, String apiKey) throws Exception {
        Map<String, String> headers = Map.of("x-api-key", nullToEmpty(apiKey), "anthropic-version", "2023-06-01");
        List<DiscoveredModel> out = new ArrayList<>();
        String afterId = null;
        for (int page = 0; page < ANTHROPIC_MAX_PAGES; page++) {
            String url = base + "/models?limit=1000" + (afterId == null ? "" : "&after_id=" + URLEncoder.encode(afterId, StandardCharsets.UTF_8));
            JsonNode body = get(url, headers);
            for (JsonNode m : body.path("data")) {
                out.add(new DiscoveredModel(m.path("id").asText(), null, null));
            }
            if (!body.path("has_more").asBoolean(false) || !body.hasNonNull("last_id")) {
                break;
            }
            afterId = body.get("last_id").asText();
        }
        return out;
    }

    private List<DiscoveredModel> azure(String endpoint, String apiKey) throws Exception {
        String url = endpoint + "/openai/deployments?api-version=" + AZURE_DEPLOYMENTS_API_VERSION;
        try {
            JsonNode body = get(url, Map.of("api-key", nullToEmpty(apiKey)));
            List<DiscoveredModel> out = new ArrayList<>();
            for (JsonNode d : body.path("data")) {
                out.add(new DiscoveredModel(d.path("id").asText(), null, d.path("model").asText(null)));
            }
            return out;
        } catch (ProviderHttpException e) {
            if (e.status == 404) {
                // Resource reachable and key not rejected, but deployment listing isn't offered.
                return List.of();
            }
            throw e;
        }
    }

    private List<DiscoveredModel> bedrock(String credentialJson, String region) throws Exception {
        if (credentialJson == null || credentialJson.isBlank()) {
            throw new IllegalArgumentException("Bedrock needs a secret holding {\"accessKeyId\":\"…\",\"secretAccessKey\":\"…\"}");
        }
        JsonNode node;
        try {
            node = json.readTree(credentialJson);
        } catch (Exception e) {
            throw new IllegalArgumentException("Bedrock secret must be JSON {\"accessKeyId\":\"…\",\"secretAccessKey\":\"…\"}");
        }
        String accessKeyId = node.path("accessKeyId").asText("");
        String secret = node.path("secretAccessKey").asText("");
        if (accessKeyId.isBlank() || secret.isBlank()) {
            throw new IllegalArgumentException("Bedrock secret must set accessKeyId and secretAccessKey");
        }
        String effectiveRegion = region != null && !region.isBlank() ? region : node.path("region").asText("us-east-1");
        try (BedrockClient client = BedrockClient.builder()
                .region(Region.of(effectiveRegion))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKeyId, secret)))
                .build()) {
            ListFoundationModelsResponse response = client.listFoundationModels(b -> { });
            List<DiscoveredModel> out = new ArrayList<>();
            for (FoundationModelSummary s : response.modelSummaries()) {
                boolean embedding = s.outputModalities() != null && s.outputModalities().contains(ModelModality.EMBEDDING);
                out.add(new DiscoveredModel(s.modelId(), embedding ? "EMBEDDING" : null, null));
            }
            return out;
        }
    }

    private JsonNode get(String url, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(requestTimeout).GET()
                .header("Accept", "application/json");
        headers.forEach((k, v) -> {
            if (v != null && !v.isEmpty()) {
                builder.header(k, v);
            }
        });
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        int status = response.statusCode();
        if (status / 100 != 2) {
            throw new ProviderHttpException(status, describeStatus(status));
        }
        return json.readTree(response.body());
    }

    static String describeStatus(int status) {
        return switch (status) {
            case 401 -> "401 invalid key";
            case 403 -> "403 key has no access";
            case 404 -> "404 not found: check the base URL";
            case 429 -> "429 rate limited: try again shortly";
            default -> "Provider answered HTTP " + status;
        };
    }

    private static Map<String, String> bearer(String apiKey) {
        return apiKey == null || apiKey.isBlank() ? Map.of() : Map.of("Authorization", "Bearer " + apiKey);
    }

    private static String base(String override, String fallback) {
        return stripSlash(override == null || override.isBlank() ? fallback : override.trim());
    }

    private static String requireBase(String baseUrl, String label) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException(label + " needs a base URL");
        }
        String trimmed = baseUrl.trim();
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            throw new IllegalArgumentException("Base URL must start with http:// or https://");
        }
        return stripSlash(trimmed);
    }

    private static String stripSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String hostOf(DiscoveryRequest request) {
        try {
            String base = request.baseUrl() != null && !request.baseUrl().isBlank() ? request.baseUrl()
                    : switch (request.provider()) {
                        case ANTHROPIC -> ANTHROPIC_DEFAULT_BASE;
                        case OLLAMA -> OLLAMA_DEFAULT_BASE;
                        case MISTRAL_AI -> MISTRAL_DEFAULT_BASE;
                        case HUGGING_FACE -> HUGGING_FACE_DEFAULT_BASE;
                        case GOOGLE_AI_GEMINI -> GOOGLE_AI_DEFAULT_BASE;
                        case WATSONX -> WATSONX_DEFAULT_BASE;
                        default -> OPENAI_DEFAULT_BASE;
                    };
            URI uri = URI.create(base.trim());
            return uri.getPort() > 0 ? uri.getHost() + ":" + uri.getPort() : uri.getHost();
        } catch (Exception e) {
            return "the provider";
        }
    }

    private static long elapsed(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }

    static final class ProviderHttpException extends Exception {
        final int status;

        ProviderHttpException(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}
