package com.platform.langchain4j.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.langchain4j.retrieval.KeywordSearch;
import com.platform.langchain4j.retrieval.KeywordStopwords;
import com.platform.langchain4j.retrieval.RetrievalRelevance;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * BM25-style keyword search over a {@code PgVectorEmbeddingStore} table ({@code embedding_id},
 * {@code text}, {@code metadata} json) using Postgres full text:
 * <pre>
 * ts_rank_cd(to_tsvector('&lt;cfg&gt;', coalesce(text, '')), q, 32)   -- 32: rank / (rank + 1), in 0..1
 * </pre>
 * The query is the question's lexemes OR-ed together ({@code plainto_tsquery} with {@code &} turned
 * into {@code |}), so a natural-language question matches chunks sharing any of its terms and
 * cover-density ranking rewards the ones sharing most of them close together. ({@code ts_rank_cd} is
 * not literally Okapi BM25 — Postgres core has no BM25 — but it is the standard term-frequency /
 * proximity ranking it offers without extensions.)
 *
 * <p>Under the {@code simple} configuration (which keeps every word) the question's stopwords are
 * dropped first ({@link KeywordStopwords}), so a chunk can only match on a real term, and a question
 * made only of stopwords has no keyword hits. A language configuration drops its own stopwords.
 *
 * <p>A GIN expression index on exactly that {@code to_tsvector} expression is created
 * asynchronously the first time a table is searched with a configuration ({@code CREATE INDEX IF NOT
 * EXISTS}, failures — e.g. a read-only role — are logged once and searches seq-scan). Table and
 * configuration are validated identifiers inlined into the SQL; the query text is always bound.
 */
public final class PgFullTextSearch implements KeywordSearch {

    private static final Logger log = LoggerFactory.getLogger(PgFullTextSearch.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern IDENTIFIER = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,62}$");
    private static final Set<String> INDEXED = ConcurrentHashMap.newKeySet();

    private final DataSource dataSource;
    private final String table;
    private final String language;
    private final String metadataKey;
    private final String metadataValue;

    /**
     * @param metadataKey   optional metadata filter (e.g. {@code knowledgeBaseId} in a collection shared by several KBs)
     * @param metadataValue its required value
     */
    public PgFullTextSearch(DataSource dataSource, String table, String language, String metadataKey, String metadataValue) {
        if (table == null || !IDENTIFIER.matcher(table).matches()) {
            throw new IllegalArgumentException("Not a valid table name for keyword search: " + table);
        }
        String lang = language == null || language.isBlank() ? "simple" : language.toLowerCase(Locale.ROOT);
        if (!LANGUAGES.contains(lang)) {
            throw new IllegalArgumentException("Unsupported keyword language: " + language);
        }
        this.dataSource = dataSource;
        this.table = table;
        this.language = lang;
        this.metadataKey = metadataKey;
        this.metadataValue = metadataValue;
    }

    /** The tsvector expression — identical in the index and the query, so the planner can use the index. */
    String documentExpression() {
        return "to_tsvector('" + language + "'::regconfig, coalesce(text, ''))";
    }

    String sql() {
        String filter = metadataKey == null ? "" : " AND (metadata->>?) = ?";
        return "SELECT embedding_id::text AS id, text, metadata::text AS md, ts_rank_cd(" + documentExpression() + ", q, 32) AS rank"
                + " FROM \"" + table + "\", (SELECT replace(plainto_tsquery('" + language + "'::regconfig, ?)::text, ' & ', ' | ')::tsquery AS q) query"
                + " WHERE " + documentExpression() + " @@ q" + filter
                + " ORDER BY rank DESC LIMIT ?";
    }

    @Override
    public List<Content> search(String query, int maxResults) {
        String terms = "simple".equals(language) ? KeywordStopwords.withoutStopwords(query) : query;
        if (terms == null || terms.isBlank()) {
            return List.of();
        }
        ensureIndex();
        List<Content> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql())) {
            int i = 1;
            ps.setString(i++, terms);
            if (metadataKey != null) {
                ps.setString(i++, metadataKey);
                ps.setString(i++, metadataValue);
            }
            ps.setInt(i, Math.max(1, maxResults));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(toContent(rs.getString("id"), rs.getString("text"), rs.getString("md"), rs.getDouble("rank")));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Keyword search failed: " + e.getMessage(), e);
        }
        return out;
    }

    static Content toContent(String id, String text, String metadataJson, double rank) {
        Metadata metadata = new Metadata();
        if (metadataJson != null && !metadataJson.isBlank()) {
            try {
                JsonNode node = MAPPER.readTree(metadataJson);
                node.fields().forEachRemaining(e -> {
                    JsonNode v = e.getValue();
                    if (v.isIntegralNumber()) {
                        metadata.put(e.getKey(), v.asLong());
                    } else if (v.isNumber()) {
                        metadata.put(e.getKey(), v.asDouble());
                    } else if (!v.isNull()) {
                        metadata.put(e.getKey(), v.isTextual() ? v.asText() : v.toString());
                    }
                });
            } catch (Exception e) {
                // Unreadable metadata: keep the hit without it.
            }
        }
        metadata.put(RetrievalRelevance.KEYWORD_SCORE, RetrievalRelevance.keyword(rank));
        return Content.from(TextSegment.from(text == null ? "" : text, metadata),
                Map.of(ContentMetadata.EMBEDDING_ID, id));
    }

    private void ensureIndex() {
        String key = System.identityHashCode(dataSource) + "/" + table + "/" + language;
        if (!INDEXED.add(key)) {
            return;
        }
        String name = (table.length() > 40 ? table.substring(0, 40) : table) + "_fts_" + language;
        String ddl = "CREATE INDEX IF NOT EXISTS \"" + name + "\" ON \"" + table + "\" USING gin (" + documentExpression() + ")";
        CompletableFuture.runAsync(() -> {
            try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
                st.execute(ddl);
            } catch (SQLException e) {
                log.info("Could not create full-text index on {} ({}); keyword search will scan the table", table, e.getMessage());
            }
        });
    }
}
