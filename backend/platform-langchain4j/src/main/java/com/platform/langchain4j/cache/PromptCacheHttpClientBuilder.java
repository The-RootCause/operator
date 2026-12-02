package com.platform.langchain4j.cache;

import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpClientBuilder;
import dev.langchain4j.http.client.HttpClientBuilderLoader;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.sse.HttpStreamingEvent;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.http.client.sse.ServerSentEventParser;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.function.UnaryOperator;

/**
 * An {@link HttpClientBuilder} that wraps LangChain4j's default HTTP client (the same one the
 * OpenAI/Anthropic model builders load when none is given) and passes every outgoing request body
 * through a {@link PromptCacheRequestRewriter}. Only installed on a model when prompt caching is
 * on, so a model with caching off keeps the library's own client and sends exactly the bytes it
 * always did.
 */
public final class PromptCacheHttpClientBuilder implements HttpClientBuilder {

    private final HttpClientBuilder delegate;
    private final UnaryOperator<String> bodyRewriter;

    public PromptCacheHttpClientBuilder(HttpClientBuilder delegate, UnaryOperator<String> bodyRewriter) {
        this.delegate = delegate;
        this.bodyRewriter = bodyRewriter;
    }

    /** Wraps the default client for {@code config}/{@code mode}. */
    public static PromptCacheHttpClientBuilder forConfig(PromptCacheConfig config, PromptCacheConfig.Mode mode) {
        PromptCacheRequestRewriter rewriter = new PromptCacheRequestRewriter(config, mode);
        return new PromptCacheHttpClientBuilder(HttpClientBuilderLoader.loadHttpClientBuilder(), rewriter::rewrite);
    }

    @Override
    public Duration connectTimeout() {
        return delegate.connectTimeout();
    }

    @Override
    public HttpClientBuilder connectTimeout(Duration timeout) {
        delegate.connectTimeout(timeout);
        return this;
    }

    @Override
    public Duration readTimeout() {
        return delegate.readTimeout();
    }

    @Override
    public HttpClientBuilder readTimeout(Duration timeout) {
        delegate.readTimeout(timeout);
        return this;
    }

    @Override
    public HttpClient build() {
        return new RewritingHttpClient(delegate.build(), bodyRewriter);
    }

    /** Rewrites the body, then hands the request to the real client unchanged otherwise. */
    static final class RewritingHttpClient implements HttpClient {

        private final HttpClient delegate;
        private final UnaryOperator<String> bodyRewriter;

        RewritingHttpClient(HttpClient delegate, UnaryOperator<String> bodyRewriter) {
            this.delegate = delegate;
            this.bodyRewriter = bodyRewriter;
        }

        HttpRequest rewrite(HttpRequest request) {
            if (request == null || request.body() == null) {
                return request;
            }
            String rewritten = bodyRewriter.apply(request.body());
            if (rewritten == null || rewritten.equals(request.body())) {
                return request;
            }
            // The built request's url already carries its query string, so no queryParams here.
            return HttpRequest.builder()
                    .method(request.method())
                    .url(request.url())
                    .headers(request.headers())
                    .body(rewritten)
                    .build();
        }

        @Override
        public SuccessfulHttpResponse execute(HttpRequest request) {
            return delegate.execute(rewrite(request));
        }

        @Override
        public CompletableFuture<SuccessfulHttpResponse> executeAsync(HttpRequest request) {
            return delegate.executeAsync(rewrite(request));
        }

        @Override
        public void execute(HttpRequest request, ServerSentEventListener listener) {
            delegate.execute(rewrite(request), listener);
        }

        @Override
        public void execute(HttpRequest request, ServerSentEventParser parser, ServerSentEventListener listener) {
            delegate.execute(rewrite(request), parser, listener);
        }

        @Override
        public Flow.Publisher<HttpStreamingEvent> stream(HttpRequest request) {
            return delegate.stream(rewrite(request));
        }

        @Override
        public Flow.Publisher<HttpStreamingEvent> stream(HttpRequest request, ServerSentEventParser parser) {
            return delegate.stream(rewrite(request), parser);
        }
    }
}
