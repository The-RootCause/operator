package com.platform.langchain4j.integration.adapters;

import com.platform.domain.integration.VectorDatabaseProvider;
import com.platform.domain.integration.VectorDatabaseSpec;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.oracle.CreateOption;
import dev.langchain4j.store.embedding.oracle.OracleEmbeddingStore;
import oracle.jdbc.pool.OracleDataSource;
import org.springframework.stereotype.Component;

import java.util.Locale;

/** Oracle Database 23ai (AI Vector Search): {@code jdbcUrl} (jdbc:oracle:thin:@…), {@code user}; password = credential. */
@Component
public class OracleAdapter implements VectorStoreAdapter {

    @Override
    public VectorDatabaseProvider provider() {
        return VectorDatabaseProvider.ORACLE;
    }

    @Override
    public String normalizeCollection(String name) {
        return Endpoints.identifier(name, 128, false).toUpperCase(Locale.ROOT);
    }

    @Override
    public EmbeddingStore<TextSegment> build(VectorDatabaseSpec spec, String collection, int dimension, boolean create) throws Exception {
        String url = Endpoints.require(spec.connection(), "jdbcUrl", "JDBC URL");
        if (!url.startsWith("jdbc:oracle:")) {
            throw new IllegalArgumentException("JDBC URL must start with jdbc:oracle:thin:@");
        }
        OracleDataSource ds = new OracleDataSource();
        ds.setURL(url);
        ds.setUser(Endpoints.require(spec.connection(), "user", "User"));
        ds.setPassword(spec.credential() == null ? "" : spec.credential());
        ds.setLoginTimeout(8);
        return OracleEmbeddingStore.builder()
                .dataSource(ds)
                .embeddingTable(collection, create ? CreateOption.CREATE_IF_NOT_EXISTS : CreateOption.CREATE_NONE)
                .build();
    }
}
