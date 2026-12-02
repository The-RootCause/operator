package com.platform.auth;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Status codes an anonymous caller sees on the session chain, through a real servlet container
 * (MockMvc never performs the ERROR dispatch to {@code /error}, which is where this broke): a POST
 * to {@code /auth/login} without its CSRF token is the documented 403, not an empty 401 that reads
 * like bad credentials, while a protected API is still 401.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "platform.runtime.session.sweeper-enabled=false"})
class SessionChainErrorStatusIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    @LocalServerPort int port;

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    @Test
    void loginWithoutCsrfTokenIsForbiddenNotUnauthorized() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"dev\",\"password\":\"dev\"}")));

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.headers().allValues("Set-Cookie")).noneMatch(c -> c.startsWith("SESSION="));
    }

    @Test
    void logoutWithoutCsrfTokenIsForbidden() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/auth/logout"))
                .POST(HttpRequest.BodyPublishers.noBody()));

        assertThat(response.statusCode()).isEqualTo(403);
    }

    @Test
    void protectedApiStillAnswers401ToAnonymousCallers() throws Exception {
        assertThat(send(HttpRequest.newBuilder(uri("/api/v1/orgs")).GET()).statusCode()).isEqualTo(401);
        assertThat(send(HttpRequest.newBuilder(uri("/bff/session")).GET()).statusCode()).isEqualTo(401);
    }

    @Test
    void theErrorPageLeaksNoInternals() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/auth/login"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}")));

        assertThat(response.body()).doesNotContain("Exception").doesNotContain("trace");
    }
}
