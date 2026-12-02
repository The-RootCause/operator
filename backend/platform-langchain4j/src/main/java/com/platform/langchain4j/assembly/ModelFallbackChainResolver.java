package com.platform.langchain4j.assembly;

import com.platform.domain.ModelConfig;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Pure, framework-free logic for walking a {@link ModelConfig#fallbackModelConfigId()} chain into
 * an ordered list (primary first, then each fallback in turn) — the "fallback of the fallback
 * model" chain the fallback-model-chains feature is built around.
 *
 * <p>Lives in {@code platform-langchain4j} (not {@code platform-application}, where the actual
 * retry/backoff engine that touches Postgres and decrypts API keys lives — see that module's
 * {@code ModelFallbackRetryExecutor} javadoc) specifically because it needs no persistence access:
 * the caller supplies a plain {@code Function<UUID, Optional<ModelConfig>>} lookup, so this class
 * stays unit-testable with zero Spring/DB wiring, and is reusable wherever a chain needs walking.
 *
 * <p><b>Cycle detection is mandatory, not optional</b> (see root task's design decision #2): a
 * misconfigured {@code A -> B -> A} chain must never spin forever. {@link #resolveChain} tracks
 * visited ids and throws {@link IllegalStateException} the moment a chain would revisit a config
 * already in it — this is the <em>runtime</em> guard, defense in depth alongside
 * {@code platform-application}'s save-time validation ({@code ModelConfigQueryService}), which
 * should normally prevent a cycle from ever being persisted in the first place. Both exist
 * deliberately: save-time validation can't catch data that was written before the check existed (or
 * ever bypassed some other way), so the runtime walk re-checks unconditionally on every turn.
 */
public final class ModelFallbackChainResolver {

    private ModelFallbackChainResolver() {
    }

    /**
     * Walks {@code primary}'s fallback chain via {@code lookup}, returning an ordered,
     * defensively-copied list starting with {@code primary} itself. A fallback id that
     * {@code lookup} can't resolve (e.g. the target was deleted) silently ends the chain there
     * rather than failing the whole turn — the primary (and any fallbacks already resolved) is
     * still usable.
     *
     * @throws IllegalStateException if the chain revisits a model config id already seen — a cycle.
     */
    public static List<ModelConfig> resolveChain(ModelConfig primary, Function<UUID, Optional<ModelConfig>> lookup) {
        List<ModelConfig> chain = new ArrayList<>();
        Set<UUID> visited = new LinkedHashSet<>();
        ModelConfig current = primary;
        while (current != null) {
            if (!visited.add(current.id())) {
                throw new IllegalStateException(
                        "Fallback model config chain contains a cycle: model config " + current.id()
                                + " is reachable from itself via fallbackModelConfigId (chain so far: "
                                + visited + ")");
            }
            chain.add(current);
            UUID fallbackId = current.fallbackModelConfigId();
            current = fallbackId == null ? null : lookup.apply(fallbackId).orElse(null);
        }
        return List.copyOf(chain);
    }
}
