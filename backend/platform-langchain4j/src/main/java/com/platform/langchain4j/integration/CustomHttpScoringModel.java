package com.platform.langchain4j.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.scoring.ScoringModel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The "Custom endpoint" reranker (contract v2 §2): any scoring API over HTTP that speaks
 * <pre>
 * POST {url}
 * Authorization: Bearer &lt;credential&gt;        (only when a credential is configured)
 * Content-Type: application/json
 * {"query": "How do I reset my password?", "documents": ["passage 1", "passage 2"], "model": "&lt;model or null&gt;"}
 *
 * 200 {"scores": [0.12, 0.94]}                   (one score per document, same order; higher = more relevant)
 * </pre>
 * Cohere/Jina ({@code {"results": [{"index", "relevance_score"}]}}) and Hugging Face TEI
 * ({@code [{"index", "score"}]}) response shapes are accepted too ({@link RerankResponseParser}).
 * With connection field {@code requestFormat: tei} the documents are sent as {@code "texts"}
 * (TEI's {@code /rerank} body) instead of {@code "documents"}.
 * A non-2xx status becomes {@link HttpException} (status + up to 300 chars of body), so the usual
 * "401 Unauthorized — check the API key" mapping applies.
 */
public class CustomHttpScoringModel implements ScoringModel {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final URI url;
    private final String credential;
    private final String model;
    private final Duration timeout;
    private final HttpClient httpClient;

    private final boolean teiRequest;

    /** @param requestFormat {@code tei} sends {@code {"query", "texts"}}; anything else the default body */
    public CustomHttpScoringModel(String url, String credential, String model, Duration timeout, String requestFormat) {
        this.teiRequest = "tei".equalsIgnoreCase(requestFormat == null ? "" : requestFormat.trim());
        this.url = EmbeddingStoreFactoryImpl.parseUrl(url, -1);
        this.credential = credential;
        this.model = model;
        this.timeout = timeout;
        this.httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    @Override
    public Response<List<Double>> scoreAll(List<TextSegment> segments, String query) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("query", query);
            List<String> texts = segments.stream().map(TextSegment::text).toList();
            if (teiRequest) {
                body.put("texts", texts);
            } else {
                body.put("documents", texts);
                body.put("model", model);
            }
            HttpRequest.Builder request = HttpRequest.newBuilder(url)
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)));
            if (credential != null && !credential.isBlank()) {
                request.header("Authorization", "Bearer " + credential);
            }
            HttpResponse<String> response = httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String text = response.body() == null ? "" : response.body();
                throw new HttpException(response.statusCode(), text.length() > 300 ? text.substring(0, 300) : text);
            }
            return Response.from(RerankResponseParser.parse(MAPPER.readTree(response.body()), segments.size()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }
}
