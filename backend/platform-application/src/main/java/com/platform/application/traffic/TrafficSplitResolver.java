package com.platform.application.traffic;

import com.platform.persistence.jpa.entity.EnvironmentTrafficSplitEntity;
import com.platform.persistence.jpa.repository.EnvironmentTrafficSplitRepository;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/**
 * Reusable routing building block: given a source environment and an inbound conversation's
 * external user id, decides whether that conversation should actually be served by a different
 * (target) environment, per an admin-configured percentage-based traffic-split rule.
 *
 * <p><strong>Consistent per user id, not random-per-request</strong>: routing is a deterministic
 * function of {@code externalUserId} (an FNV-1a 64-bit hash of the id, bucketed into {@code [0,
 * 100)} and compared against the rule's {@code percentage}) — the same external user always lands
 * in the same variant across calls, unlike a per-request coin flip. See {@link #stableBucket} for
 * the hash.
 *
 * <p>This is a plain Spring-managed bean with one public method. It is injected and called by
 * {@code com.platform.application.compat.VoiceflowCompatService#interact} — the
 * Voiceflow-compatible {@code POST /state/user/{userId}/interact} endpoint — immediately after that
 * service resolves the {@code versionID}/default environment and before it resolves the agent, so a
 * split's target environment can carry a completely different agent roster than the source. It is
 * deliberately <em>not</em> wired into {@code ChatExecutionService#startConversation} (the platform's
 * own internal chat-testing path backing {@code ConversationController}) — see that method's
 * javadoc for why.
 */
@Service
public class TrafficSplitResolver {

    private final EnvironmentTrafficSplitRepository trafficSplitRepository;

    public TrafficSplitResolver(EnvironmentTrafficSplitRepository trafficSplitRepository) {
        this.trafficSplitRepository = trafficSplitRepository;
    }

    /**
     * @param sourceEnvironmentId the environment a conversation would be routed to by default
     * @param externalUserId      the caller-supplied end-user id (e.g. the Voiceflow-compatible
     *                             interact endpoint's {@code userId} path variable)
     * @return {@code sourceEnvironmentId} unchanged if no enabled split rule exists for it, or if
     *         this user's stable bucket falls outside the configured percentage; otherwise the
     *         rule's {@code targetEnvironmentId}
     */
    public UUID resolveEnvironment(UUID sourceEnvironmentId, String externalUserId) {
        List<EnvironmentTrafficSplitEntity> splits = trafficSplitRepository
                .findBySourceEnvironmentIdAndEnabledTrueOrderByCreatedAtAscIdAsc(sourceEnvironmentId);
        if (splits.isEmpty()) {
            return sourceEnvironmentId;
        }
        return pick(splits, stableBucket(externalUserId == null ? "" : externalUserId), sourceEnvironmentId);
    }

    /**
     * Every enabled rule owns a consecutive slice of the {@code [0, 100)} bucket space, in the
     * repository's stable order: with 30% → A and 20% → B, buckets 0–29 go to A, 30–49 to B and
     * 50–99 stay on the source. {@code TrafficSplitService} rejects any change that would push
     * the enabled total above 100, so every configured percentage is honored exactly (before, only
     * the first enabled rule was ever applied and the rest were silently ignored). Should an
     * over-allocated legacy config still exist, slices past 100 are simply unreachable.
     */
    static UUID pick(List<EnvironmentTrafficSplitEntity> orderedEnabledSplits, int bucket, UUID sourceEnvironmentId) {
        int upperBound = 0;
        for (EnvironmentTrafficSplitEntity split : orderedEnabledSplits) {
            upperBound += Math.max(0, split.getPercentage());
            if (bucket < upperBound) {
                return split.getTargetEnvironmentId();
            }
        }
        return sourceEnvironmentId;
    }

    /**
     * FNV-1a 64-bit hash of {@code key}, reduced to a bucket in {@code [0, 100)}. Deterministic
     * across calls/JVMs/restarts (no salting, no randomness) — the only property that matters for
     * "same user id always yields the same result".
     */
    static int stableBucket(String key) {
        long hash = 0xcbf29ce484222325L; // FNV offset basis
        for (byte b : key.getBytes(StandardCharsets.UTF_8)) {
            hash ^= (b & 0xff);
            hash *= 0x100000001b3L; // FNV prime
        }
        return (int) (Math.floorMod(hash, 100L));
    }
}
