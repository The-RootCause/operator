package com.platform.langchain4j.integration;

import java.util.List;
import java.util.Optional;

/**
 * Outcome of the vector database round-trip test in ONE environment (contract v2 §3): six ordered
 * steps; after the first FAILED step every following step is SKIPPED.
 */
public record RoundTripResult(List<Step> steps, List<SampleHit> sampleSearch) {

    public enum Status { OK, FAILED, SKIPPED }

    /**
     * @param key     REACH | CREATE_COLLECTION | CHECK_COLLECTION | WRITE_SAMPLES | SEARCH | FILTER | DELETE_SAMPLES
     * @param code    short failure code for the matrix cell ("403", "401", "timeout", "missing", ...) or null
     * @param message clean one-sentence failure description or null
     */
    public record Step(String key, Status status, long latencyMs, String code, String message) {
    }

    public record SampleHit(String text, double score, boolean expected) {
    }

    public boolean passed() {
        // A step SKIPPED with code "n/a" (operation not supported by this provider, e.g. Vespa filters) doesn't fail the run.
        return steps.stream().allMatch(s -> s.status() == Status.OK || (s.status() == Status.SKIPPED && "n/a".equals(s.code())));
    }

    public Optional<Step> firstFailure() {
        return steps.stream().filter(s -> s.status() == Status.FAILED).findFirst();
    }
}
