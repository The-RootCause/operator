package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.pgvector.PgVectorEmbeddingStore;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.util.Optional;

/**
 * External Postgres + pgvector: {@code jdbcUrl}, {@code schema}, {@code user}; password = the
 * credential. LangChain4j's PgVectorEmbeddingStore always uses cosine distance.
 */
@Component
public class PgVectorAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.PGVECTOR;
    }

    @Override
    public String normalizeCollection(String name) {
        return Endpoints.identifier(name, 63, true);
    }

    @Override
    public void reach(VectorDatabaseSpec spec) throws Exception {
        try (Connection c = dataSource(spec).getConnection()) {
            c.createStatement().execute("SELECT 1");
        }
    }

    @Override
    public Optional<Boolean> collectionExists(VectorDatabaseSpec spec, String collection) throws Exception {
        try (Connection c = dataSource(spec).getConnection(); var ps = c.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            ps.setString(1, collection);
            try (ResultSet rs = ps.executeQuery()) {
                return Optional.of(rs.next() && rs.getBoolean(1));
            }
        }
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) {
        return PgVectorEmbeddingStore.datasourceBuilder()
                .datasource(dataSource(spec))
                .table(collection)
                .dimension(dimension)
                .createTable(create)
                .build();
    }

    /** Not pooled: PgVectorEmbeddingStore opens/closes a connection per operation. */
    public static DataSource dataSource(VectorDatabaseSpec spec) {
        String jdbcUrl = Endpoints.require(spec.connection(), "jdbcUrl", "JDBC URL");
        if (!jdbcUrl.startsWith("jdbc:postgresql://")) {
            throw new IllegalArgumentException("JDBC URL must start with jdbc:postgresql://");
        }
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(jdbcUrl);
        ds.setUser(Endpoints.require(spec.connection(), "user", "User"));
        if (spec.credential() != null) {
            ds.setPassword(spec.credential());
        }
        String schema = Endpoints.str(spec.connection(), "schema", "public");
        ds.setCurrentSchema(Endpoints.identifier(schema, 63, false));
        ds.setConnectTimeout(8);
        ds.setLoginTimeout(8);
        ds.setSocketTimeout(60);
        return ds;
    }
}
