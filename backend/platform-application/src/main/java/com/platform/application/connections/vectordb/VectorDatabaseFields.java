package com.platform.application.connections.vectordb;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.domain.integration.VectorDatabaseProvider;

import java.util.ArrayList;
import java.util.List;

/**
 * Provider connection fields for the vector database wizard's "Connection" step
 * ({@code GET /projects/{projectId}/vector-databases/catalog/{provider}/fields}). Keys are exactly what
 * the provider's {@code VectorStoreAdapter} reads. The list ends with one {@code type: "credential"}
 * entry (key {@code credentialRef}) describing what the Credentials step's secret is for this provider
 * and whether it's required — it is never a connection field itself.
 */
public final class VectorDatabaseFields {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Field(String key, String label, String type, boolean required, String placeholder, String help,
                        List<Option> options, Object defaultValue) {
    }

    public record Option(String value, String label) {
    }

    private VectorDatabaseFields() {
    }

    private static Field text(String key, String label, boolean required, String placeholder, String help) {
        return new Field(key, label, "text", required, placeholder, help, null, null);
    }

    private static Field textDefault(String key, String label, String defaultValue, String help) {
        return new Field(key, label, "text", false, defaultValue, help, null, defaultValue);
    }

    private static Field url(String key, String label, String placeholder, String help) {
        return new Field(key, label, "url", true, placeholder, help, null, null);
    }

    private static Field credential(String label, boolean required, String help) {
        return new Field("credentialRef", label, "credential", required, "secrets.MY_KEY", help, null, null);
    }

    /** Connection fields only (no credential entry). */
    public static List<Field> connectionFields(VectorDatabaseProvider provider) {
        return forProvider(provider).stream().filter(f -> !"credential".equals(f.type())).toList();
    }

    public static boolean credentialRequired(VectorDatabaseProvider provider) {
        return forProvider(provider).stream().anyMatch(f -> "credential".equals(f.type()) && f.required());
    }

    public static List<Field> forProvider(VectorDatabaseProvider provider) {
        List<Field> f = new ArrayList<>();
        switch (provider) {
            case PINECONE -> {
                f.add(new Field("cloud", "Cloud", "select", false, null, "Where new serverless indexes are created.",
                        List.of(new Option("AWS", "AWS"), new Option("GCP", "Google Cloud"), new Option("AZURE", "Azure")), "AWS"));
                f.add(textDefault("region", "Region", "us-east-1", null));
                f.add(textDefault("namespace", "Namespace", "default", null));
                f.add(credential("API key", true, null));
            }
            case QDRANT -> {
                f.add(url("url", "Cluster URL", "https://acme-eu.cloud.qdrant.io:6334",
                        "gRPC endpoint (port 6334). Self-hosted in this stack: http://qdrant:6334."));
                f.add(text("region", "Region", false, "eu-west", "Shown on the connection; not used to connect."));
                f.add(credential("API key", false, "Required for Qdrant Cloud."));
            }
            case WEAVIATE -> {
                f.add(url("url", "Cluster URL", "https://acme.weaviate.network", "In this stack: http://weaviate:8080."));
                f.add(credential("API key", false, "Required for Weaviate Cloud."));
            }
            case PGVECTOR -> {
                f.add(text("jdbcUrl", "JDBC URL", true, "jdbc:postgresql://db.internal:5432/vectors",
                        "The pgvector extension must be installed (or creatable by this user)."));
                f.add(textDefault("schema", "Schema", "public", null));
                f.add(text("user", "User", true, "vectors", null));
                f.add(credential("Password", false, null));
            }
            case ASTRA_DB -> {
                f.add(text("databaseId", "Database id", true, "a1b2c3d4-…", "The Astra database UUID."));
                f.add(text("databaseRegion", "Region", true, "us-east1", null));
                f.add(textDefault("keyspace", "Keyspace", "default_keyspace", null));
                f.add(credential("Application token", true, "AstraCS:… token with Database Administrator role."));
            }
            case AZURE_AI_SEARCH -> {
                f.add(url("endpoint", "Endpoint", "https://acme.search.windows.net", null));
                f.add(credential("Admin API key", true, null));
            }
            case AZURE_COSMOS_MONGO_VCORE -> {
                f.add(text("databaseName", "Database", true, "platform", null));
                f.add(credential("Connection string", true, "mongodb+srv://user:password@acme.mongocluster.cosmos.azure.com/…"));
            }
            case AZURE_COSMOS_NOSQL -> {
                f.add(url("endpoint", "Endpoint", "https://acme.documents.azure.com:443/", null));
                f.add(text("databaseName", "Database", true, "platform", null));
                f.add(credential("Account key", true, null));
            }
            case CASSANDRA -> {
                f.add(text("contactPoints", "Contact points", true, "cassandra-1,cassandra-2", "Comma-separated hosts."));
                f.add(new Field("port", "Port", "number", false, "9042", null, null, 9042));
                f.add(textDefault("localDataCenter", "Local data center", "datacenter1", null));
                f.add(text("keyspace", "Keyspace", true, "platform", "Must already exist."));
                f.add(text("userName", "User", false, "cassandra", null));
                f.add(credential("Password", false, null));
            }
            case CHROMA -> {
                f.add(url("url", "URL", "http://chroma:8000", null));
                f.add(textDefault("tenant", "Tenant", "default_tenant", null));
                f.add(textDefault("database", "Database", "default_database", null));
                f.add(credential("Auth token", false, "Only if the server has token auth enabled (sent as Bearer)."));
            }
            case COUCHBASE -> {
                f.add(text("clusterUrl", "Cluster URL", true, "couchbases://cb.acme.cloud.couchbase.com", null));
                f.add(text("username", "User", true, "platform", null));
                f.add(text("bucketName", "Bucket", true, "platform", "Must already exist."));
                f.add(textDefault("scopeName", "Scope", "_default", null));
                f.add(credential("Password", true, null));
            }
            case ELASTICSEARCH -> {
                f.add(url("serverUrl", "Server URL", "https://es.acme.internal:9200", null));
                f.add(text("userName", "User", false, "elastic", "With a user the secret is its password; without, an API key."));
                f.add(credential("Password or API key", false, null));
            }
            case INFINISPAN -> {
                f.add(text("host", "Host", true, "infinispan", null));
                f.add(new Field("port", "Port", "number", false, "11222", null, null, 11222));
                f.add(text("username", "User", false, "admin", null));
                f.add(credential("Password", false, null));
            }
            case MARIADB -> {
                f.add(text("jdbcUrl", "JDBC URL", true, "jdbc:mariadb://db.internal:3306/vectors", "MariaDB 11.7 or newer."));
                f.add(text("user", "User", true, "vectors", null));
                f.add(credential("Password", false, null));
            }
            case MILVUS -> {
                f.add(url("uri", "URI", "http://milvus:19530", "Or your Zilliz Cloud endpoint."));
                f.add(textDefault("databaseName", "Database", "default", null));
                f.add(credential("Token", false, "user:password, or a Zilliz Cloud API key."));
            }
            case MONGODB_ATLAS -> {
                f.add(text("databaseName", "Database", true, "platform", null));
                f.add(credential("Connection string", true, "mongodb+srv://user:password@cluster0.abcde.mongodb.net/"));
            }
            case OPENSEARCH -> {
                f.add(url("serverUrl", "Server URL", "https://opensearch.acme.internal:9200", null));
                f.add(text("userName", "User", false, "admin", "With a user the secret is its password; without, an API key."));
                f.add(credential("Password or API key", false, null));
            }
            case ORACLE -> {
                f.add(text("jdbcUrl", "JDBC URL", true, "jdbc:oracle:thin:@db.acme.internal:1521/FREEPDB1", "Oracle Database 23ai."));
                f.add(text("user", "User", true, "vectors", null));
                f.add(credential("Password", true, null));
            }
            case TABLESTORE -> {
                f.add(url("endpoint", "Endpoint", "https://acme.cn-hangzhou.ots.aliyuncs.com", null));
                f.add(text("instanceName", "Instance", true, "acme", null));
                f.add(text("accessKeyId", "Access key id", true, "LTAI…", null));
                f.add(credential("Access key secret", true, null));
            }
            case VESPA -> {
                f.add(url("url", "Endpoint URL", "https://acme.vespa-app.cloud", "The document type (collection) must already be deployed."));
                f.add(textDefault("namespace", "Namespace", "platform", null));
                f.add(textDefault("clusterName", "Content cluster", "content", null));
                f.add(textDefault("rankProfile", "Rank profile", "semantic_similarity", null));
                f.add(text("certPath", "Client cert path", false, "/certs/data-plane-public-cert.pem", "mTLS (Vespa Cloud); file on the backend."));
                f.add(text("keyPath", "Client key path", false, "/certs/data-plane-private-key.pem", null));
            }
            case REDIS -> {
                f.add(text("host", "Host", true, "redis", null));
                f.add(new Field("port", "Port", "number", false, "6379", null, null, 6379));
                f.add(text("user", "User", false, "default", null));
                f.add(credential("Password", false, null));
            }
            case NEO4J -> {
                f.add(text("uri", "Bolt URI", true, "neo4j+s://acme.databases.neo4j.io", null));
                f.add(text("user", "User", true, "neo4j", null));
                f.add(credential("Password", true, null));
            }
            case CLICKHOUSE -> {
                f.add(url("url", "URL", "https://acme.clickhouse.cloud:8443", null));
                f.add(textDefault("database", "Database", "default", null));
                f.add(text("user", "User", true, "default", null));
                f.add(credential("Password", false, null));
            }
            case DUCKDB -> f.add(text("path", "Database file", true, "/data/vectors.duckdb", "File on the backend host."));
            case COHERENCE -> {
                f.add(text("host", "Host", true, "coherence", null));
                f.add(new Field("port", "Port", "number", false, "1408", "gRPC proxy port", null, 1408));
            }
            case PGVECTOR_BUILTIN -> { }
        }
        return f;
    }
}
