package com.platform.api.web;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Serves Scalar's API reference UI at {@code GET /docs}, pointed at the real OpenAPI spec
 * {@code platform-api} already exposes at {@code /v3/api-docs} (springdoc-openapi-starter-webmvc-ui
 * — see {@code build.gradle.kts}'s comment). A trivial controller returning a static HTML string
 * rather than a {@code src/main/resources/static} asset, specifically to get one unambiguous exact
 * URL ({@code /docs}, no trailing-slash directory-index resolution to worry about) — see
 * {@code SecurityConfig}'s {@code "/docs", "/docs/**"} permitAll entry, which covers this path.
 *
 * <p>The embed snippet (CDN script tag + {@code Scalar.createApiReference}) is verified against
 * {@code scalar/scalar}'s own README before use, not guessed — see that project's docs if this
 * ever needs to pin a specific version instead of tracking latest.
 *
 * <p><b>Naming</b>: titled "Runtime API Reference" — never "Voiceflow API" — even though one
 * endpoint documented here ({@link com.platform.api.controller.VoiceflowCompatConversationController})
 * is Voiceflow-compatible by wire contract. "Voiceflow-compatible" is a true technical description
 * of that endpoint, not a claim to Voiceflow's product name for this project's own UI.
 */
@RestController
public class ApiReferenceController {

    private static final String HTML = """
            <!doctype html>
            <html>
              <head>
                <title>Runtime API Reference</title>
                <meta charset="utf-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1" />
              </head>
              <body>
                <div id="app"></div>
                <script src="https://cdn.jsdelivr.net/npm/@scalar/api-reference"></script>
                <script>
                  Scalar.createApiReference('#app', {
                    url: '/v3/api-docs',
                  })
                </script>
              </body>
            </html>
            """;

    @GetMapping(value = "/docs", produces = MediaType.TEXT_HTML_VALUE)
    public String apiReference() {
        return HTML;
    }
}
