package com.platform.langchain4j.integration;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Deterministic, offline "embedding" used ONLY by the vector database round-trip test: hashed
 * bag-of-words of the configured dimension, L2-normalized. It makes the test exercise the database
 * (reach, create, write, search order, filter, delete) at the real index dimension without
 * depending on — or paying for — the embedding provider, and makes "the right passage comes first"
 * a stable assertion. Never used for real knowledge-base content.
 */
public final class ProbeEmbeddingModel implements EmbeddingModel {

    private final int dimension;

    public ProbeEmbeddingModel(int dimension) {
        if (dimension < 2) {
            throw new IllegalArgumentException("dimension must be ≥ 2");
        }
        this.dimension = dimension;
    }

    @Override
    public Response<List<Embedding>> embedAll(List<TextSegment> textSegments) {
        List<Embedding> out = new ArrayList<>(textSegments.size());
        for (TextSegment segment : textSegments) {
            out.add(embedText(segment.text()));
        }
        return Response.from(out);
    }

    Embedding embedText(String text) {
        float[] v = new float[dimension];
        Arrays.fill(v, 0.001f);
        for (String token : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (token.length() < 3) {
                continue;
            }
            int bucket = Math.floorMod(token.hashCode(), dimension);
            v[bucket] += 1f;
        }
        Embedding embedding = Embedding.from(v);
        embedding.normalize();
        return embedding;
    }

    @Override
    public int dimension() {
        return dimension;
    }
}
