package com.platform.application.traffic;

import com.platform.application.validation.FieldConflictException;
import com.platform.application.validation.InvalidFieldException;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.EnvironmentTrafficSplitEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.EnvironmentTrafficSplitRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * CRUD over {@code environment_traffic_splits} for {@code TrafficSplitController}. The percentage-
 * routing decision itself (which environment a given external user actually lands in) is a
 * separate concern — see {@link com.platform.application.traffic.TrafficSplitResolver}, the
 * reusable bean the Voiceflow-compatible interact endpoint ({@code VoiceflowCompatService.interact})
 * calls on every request.
 *
 * <p><b>Invariant: the enabled splits of one source environment total at most 100%.</b> The
 * resolver gives each enabled rule its own consecutive slice of the 0–99 bucket space, so a total
 * above 100 has no meaning (95% + 50% was accepted). Every create/update re-checks the total
 * with the new values while holding a row lock on the source environment
 * ({@link EnvironmentTrafficSplitRepository#lockSourceEnvironment}), so two concurrent requests
 * can't both pass against the same old total. A violation is a 400 field error on {@code percentage}.
 *
 * <p>Update/delete are scoped to the {@code envId} in the path: a split id belonging to a different
 * source environment is a 404, never silently edited (org access is checked against the path's
 * environment, so an unscoped lookup would let a caller reach another org's split by id).
 *
 * <p><b>Invariant: at most one rule per (source, target)</b> — a duplicate is a 409 field
 * error on {@code targetEnvironmentId}.
 */
@Service
public class TrafficSplitService {

    static final int MAX_TOTAL_PERCENTAGE = 100;

    private final EnvironmentTrafficSplitRepository trafficSplitRepository;
    private final EnvironmentRepository environmentRepository;

    public TrafficSplitService(
            EnvironmentTrafficSplitRepository trafficSplitRepository, EnvironmentRepository environmentRepository) {
        this.trafficSplitRepository = trafficSplitRepository;
        this.environmentRepository = environmentRepository;
    }

    public List<TrafficSplitSummary> listBySource(UUID sourceEnvironmentId) {
        return trafficSplitRepository.findBySourceEnvironmentId(sourceEnvironmentId).stream()
                .map(TrafficSplitService::toSummary)
                .toList();
    }

    @Transactional
    public TrafficSplitSummary create(UUID sourceEnvironmentId, UUID targetEnvironmentId, int percentage, boolean enabled) {
        EnvironmentEntity source = lockSource(sourceEnvironmentId);
        validateTarget(source, targetEnvironmentId);
        validateUniqueTarget(sourceEnvironmentId, null, targetEnvironmentId);
        validatePercentage(percentage);
        if (enabled) {
            validateTotal(sourceEnvironmentId, null, percentage);
        }

        Instant now = Instant.now();
        EnvironmentTrafficSplitEntity entity = EnvironmentTrafficSplitEntity.builder()
                .sourceEnvironmentId(sourceEnvironmentId)
                .targetEnvironmentId(targetEnvironmentId)
                .percentage(percentage)
                .enabled(enabled)
                .createdAt(now)
                .updatedAt(now)
                .build();
        return toSummary(trafficSplitRepository.save(entity));
    }

    @Transactional
    public TrafficSplitSummary update(
            UUID sourceEnvironmentId, UUID splitId, UUID targetEnvironmentId, int percentage, boolean enabled) {
        EnvironmentEntity source = lockSource(sourceEnvironmentId);
        EnvironmentTrafficSplitEntity entity = requireSplit(sourceEnvironmentId, splitId);
        validateTarget(source, targetEnvironmentId);
        validateUniqueTarget(sourceEnvironmentId, splitId, targetEnvironmentId);
        validatePercentage(percentage);
        if (enabled) {
            validateTotal(sourceEnvironmentId, splitId, percentage);
        }

        entity.setTargetEnvironmentId(targetEnvironmentId);
        entity.setPercentage(percentage);
        entity.setEnabled(enabled);
        entity.setUpdatedAt(Instant.now());
        return toSummary(trafficSplitRepository.save(entity));
    }

    @Transactional
    public void delete(UUID sourceEnvironmentId, UUID splitId) {
        requireSplit(sourceEnvironmentId, splitId);
        trafficSplitRepository.deleteById(splitId);
    }

    private EnvironmentEntity lockSource(UUID sourceEnvironmentId) {
        return trafficSplitRepository.lockSourceEnvironment(sourceEnvironmentId)
                .orElseThrow(() -> new NoSuchElementException("Environment not found: " + sourceEnvironmentId));
    }

    private void validateTarget(EnvironmentEntity source, UUID targetEnvironmentId) {
        if (targetEnvironmentId == null) {
            throw new InvalidFieldException("targetEnvironmentId", "Choose a target environment.");
        }
        if (source.getId().equals(targetEnvironmentId)) {
            throw new InvalidFieldException("targetEnvironmentId",
                    "The target must be a different environment from the one being split.");
        }
        EnvironmentEntity target = environmentRepository.findById(targetEnvironmentId)
                .orElseThrow(() -> new InvalidFieldException("targetEnvironmentId", "Target environment not found."));
        if (!target.getProjectId().equals(source.getProjectId())) {
            // Same message as "not found": never confirm that an id from another project/org exists.
            throw new InvalidFieldException("targetEnvironmentId", "Target environment not found.");
        }
    }

    /**
     * One rule per (source, target): a second rule to the same target would just be a
     * second slice of the same routing decision, so it's a 409 on {@code targetEnvironmentId} —
     * edit the existing rule instead. Race-safe because the caller holds the source row lock.
     * {@code excludeSplitId} is the split being updated (null on create).
     */
    private void validateUniqueTarget(UUID sourceEnvironmentId, UUID excludeSplitId, UUID targetEnvironmentId) {
        boolean duplicate = trafficSplitRepository.findBySourceEnvironmentId(sourceEnvironmentId).stream()
                .filter(split -> !split.getId().equals(excludeSplitId))
                .anyMatch(split -> targetEnvironmentId.equals(split.getTargetEnvironmentId()));
        if (duplicate) {
            throw new FieldConflictException("targetEnvironmentId",
                    "This environment already has a traffic split rule to that target. Edit that rule instead.");
        }
    }

    private static void validatePercentage(int percentage) {
        if (percentage < 0 || percentage > MAX_TOTAL_PERCENTAGE) {
            throw new InvalidFieldException("percentage", "Percentage must be between 0 and 100.");
        }
    }

    /**
     * Rejects the change if the source's enabled splits - the other rules as stored, plus this one
     * with its new percentage - would total more than 100. {@code excludeSplitId} is the split being
     * updated (its stored value is replaced by {@code percentage}); null on create.
     */
    private void validateTotal(UUID sourceEnvironmentId, UUID excludeSplitId, int percentage) {
        int others = trafficSplitRepository.findBySourceEnvironmentId(sourceEnvironmentId).stream()
                .filter(EnvironmentTrafficSplitEntity::isEnabled)
                .filter(split -> !split.getId().equals(excludeSplitId))
                .mapToInt(EnvironmentTrafficSplitEntity::getPercentage)
                .sum();
        if (others + percentage > MAX_TOTAL_PERCENTAGE) {
            int available = Math.max(0, MAX_TOTAL_PERCENTAGE - others);
            throw new InvalidFieldException("percentage",
                    "Enabled splits from this environment would total " + (others + percentage)
                            + "%. Other rules already use " + others + "%, so at most " + available
                            + "% is available.");
        }
    }

    private EnvironmentTrafficSplitEntity requireSplit(UUID sourceEnvironmentId, UUID splitId) {
        return trafficSplitRepository.findById(splitId)
                .filter(split -> split.getSourceEnvironmentId().equals(sourceEnvironmentId))
                .orElseThrow(() -> new NoSuchElementException("Traffic split not found: " + splitId));
    }

    private static TrafficSplitSummary toSummary(EnvironmentTrafficSplitEntity entity) {
        return new TrafficSplitSummary(
                entity.getId(),
                entity.getSourceEnvironmentId(),
                entity.getTargetEnvironmentId(),
                entity.getPercentage(),
                entity.isEnabled(),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }
}
