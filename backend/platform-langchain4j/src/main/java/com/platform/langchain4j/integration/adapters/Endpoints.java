package com.platform.langchain4j.integration.adapters;

import com.platform.langchain4j.integration.EmbeddingStoreFactoryImpl;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Field helpers shared by adapters. */
public final class Endpoints {

    private Endpoints() {
    }

    public static String str(Map<String, ?> map, String key, String defaultValue) {
        Object value = map == null ? null : map.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return defaultValue;
        }
        return String.valueOf(value).trim();
    }

    public static String require(Map<String, ?> map, String key, String label) {
        String value = str(map, key, null);
        if (value == null) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value;
    }

    public static int integer(Map<String, ?> map, String key, int defaultValue) {
        String value = str(map, key, null);
        if (value == null) {
            return defaultValue;
        }
        try {
            return (int) Double.parseDouble(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("'" + key + "' must be a number");
        }
    }

    /** Lower-case, only [a-z0-9-], ≤ max (Pinecone, Azure AI Search, Elasticsearch/OpenSearch indices). */
    public static String lowerDash(String name, int max) {
        String s = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]+", "-").replaceAll("^-+", "");
        return s.length() > max ? s.substring(0, max) : s;
    }

    /** Only [A-Za-z0-9_], must not start with a digit (SQL tables, Milvus, Cassandra). */
    public static String identifier(String name, int max, boolean lower) {
        String s = (lower ? name.toLowerCase(Locale.ROOT) : name).replaceAll("[^A-Za-z0-9_]+", "_");
        if (s.isEmpty() || Character.isDigit(s.charAt(0))) {
            s = "_" + s;
        }
        return s.length() > max ? s.substring(0, max) : s;
    }

    /**
     * REACH default: a TCP connect (5s) to the endpoint in the first present field of url / serverUrl /
     * endpoint / uri / clusterUrl / jdbcUrl / host(+port) / contactPoints. Proves DNS + routing +
     * listener; auth is exercised by the following steps.
     */
    public static void tcpProbe(Map<String, Object> connection) throws Exception {
        String host = null;
        int port = -1;
        for (String key : List.of("url", "serverUrl", "endpoint", "uri", "clusterUrl", "jdbcUrl")) {
            String raw = str(connection, key, null);
            if (raw == null) {
                continue;
            }
            String value = raw.replaceFirst("^jdbc:[a-z]+:(thin:@)?(//)?", "http://").replaceFirst("^couchbases?://", "http://")
                    .replaceFirst("^mongodb(\\+srv)?://", "http://");
            URI uri = EmbeddingStoreFactoryImpl.parseUrl(value.startsWith("http") ? value : "http://" + value, -1);
            host = uri.getHost();
            port = uri.getPort() > 0 ? uri.getPort() : raw.startsWith("https") ? 443 : 80;
            break;
        }
        if (host == null && str(connection, "host", null) != null) {
            host = str(connection, "host", null);
            port = integer(connection, "port", -1);
        }
        if (host == null && str(connection, "contactPoints", null) != null) {
            String first = str(connection, "contactPoints", null).split(",")[0].trim();
            host = first.contains(":") ? first.substring(0, first.indexOf(':')) : first;
            port = first.contains(":") ? Integer.parseInt(first.substring(first.indexOf(':') + 1)) : integer(connection, "port", 9042);
        }
        if (host == null || port <= 0) {
            return; // cloud-only SDKs (e.g. Pinecone, Astra) — REACH is exercised by the next step
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 5000);
        }
    }
}
