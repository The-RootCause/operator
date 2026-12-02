package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.EnvironmentTrafficSplitEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EnvironmentTrafficSplitRepository extends JpaRepository<EnvironmentTrafficSplitEntity, UUID> {

    List<EnvironmentTrafficSplitEntity> findBySourceEnvironmentId(UUID sourceEnvironmentId);

    /**
     * Used by {@code TrafficSplitResolver}: every enabled rule for a source, in a stable order
     * (oldest first, id as tie-break) so each rule's bucket range stays fixed as rules are added.
     */
    List<EnvironmentTrafficSplitEntity> findBySourceEnvironmentIdAndEnabledTrueOrderByCreatedAtAscIdAsc(
            UUID sourceEnvironmentId);

    /**
     * {@code SELECT ... FOR UPDATE} on the split's SOURCE environment row: serializes concurrent
     * create/update calls for the same source so the "enabled splits total at most 100%" check
     * in {@code TrafficSplitService} can't be raced past by two requests each seeing the old
     * total. Must be called inside a transaction.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from EnvironmentEntity e where e.id = :id")
    Optional<EnvironmentEntity> lockSourceEnvironment(@Param("id") UUID id);
}
