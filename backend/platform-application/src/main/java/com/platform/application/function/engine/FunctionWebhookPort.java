package com.platform.application.function.engine;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;

/** Outbound HTTP for {@code webhook} steps. Throws on SSRF-policy rejection or I/O failure. */
public interface FunctionWebhookPort {

    record Response(int status, JsonNode body) {}

    Response send(String method, String url, Map<String, String> headers, JsonNode body);
}
