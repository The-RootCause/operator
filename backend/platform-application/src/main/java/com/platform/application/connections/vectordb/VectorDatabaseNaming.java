package com.platform.application.connections.vectordb;

/**
 * Per-environment collection names. With {@code separatePerEnvironment} the environment's branch is
 * appended ({@code support-help-center__main}, {@code __staging}, ...) — the design's "Keep each
 * environment's data separate". Provider naming rules (case, allowed characters) are applied
 * afterwards by the provider's adapter ({@code EmbeddingStoreFactory.normalizeCollection}).
 */
public final class VectorDatabaseNaming {

    private VectorDatabaseNaming() {
    }

    public static String collection(String base, boolean separatePerEnvironment, String branchName) {
        return separatePerEnvironment ? base + "__" + branchName.replaceAll("[^A-Za-z0-9_-]+", "-") : base;
    }
}
