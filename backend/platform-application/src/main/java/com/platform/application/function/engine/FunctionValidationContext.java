package com.platform.application.function.engine;

/** Environment lookups the validator needs; implemented by the caller against the real index. */
public interface FunctionValidationContext {

    /** {@code modelConfigRef} is the raw ModelConfig UUID string (same form agents use in YAML {@code model}). */
    boolean modelConfigExists(String modelConfigRef);

    boolean toolExists(String toolSlug);

    /** What a {@code modelConfig} reference resolves to. */
    enum ModelRef { CHAT_MODEL, NOT_A_CHAT_MODEL, NOT_FOUND }

    /**
     * Resolves a {@code modelConfig} reference: a usable chat model, a model config of the project that
     * can't chat (an embedding model), or nothing. Defaults to {@link #modelConfigExists}, which can't
     * tell the last two apart.
     */
    default ModelRef modelConfig(String modelConfigRef) {
        return modelConfigExists(modelConfigRef) ? ModelRef.CHAT_MODEL : ModelRef.NOT_FOUND;
    }

    /** Accepts every reference; used for purely structural validation (and by the engine itself). */
    static FunctionValidationContext permissive() {
        return new FunctionValidationContext() {
            @Override
            public boolean modelConfigExists(String modelConfigRef) {
                return true;
            }

            @Override
            public boolean toolExists(String toolSlug) {
                return true;
            }
        };
    }
}
