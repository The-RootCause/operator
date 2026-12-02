package com.platform.application.sync;

import com.platform.persistence.jpa.entity.SyncConflictEntity;
import com.platform.persistence.jpa.entity.SyncConflictKind;
import com.platform.persistence.jpa.repository.SyncConflictRepository;
import com.platform.sync.ConflictNotification;
import com.platform.sync.ConflictNotificationPort;
import org.springframework.stereotype.Service;

/**
 * The backend's implementation of {@code platform-syncintegration}'s
 * {@link ConflictNotificationPort}, called by {@code platform-github-sync}'s
 * {@code SemanticDiffService} (and, on the write path, {@code GitWriteService}'s
 * {@code StaleBaseResult} handling in {@code com.platform.application.gitwrite.DefinitionWriteService})
 * whenever a conflict can't be auto-resolved. Upserts a {@code sync_conflicts} row with
 * {@code status=OPEN} — resolution (structured field-level or a deep link to the GitHub PR) is a
 * frontend concern, out of scope here.
 */
@Service
public class ConflictNotificationServiceImpl implements ConflictNotificationPort {

    private static final String STATUS_OPEN = "OPEN";

    private final SyncConflictRepository syncConflictRepository;

    public ConflictNotificationServiceImpl(SyncConflictRepository syncConflictRepository) {
        this.syncConflictRepository = syncConflictRepository;
    }

    @Override
    public void notifyConflict(ConflictNotification notification) {
        SyncConflictEntity entity = SyncConflictEntity.builder()
                .environmentId(notification.environmentId())
                .entityType(notification.entityType())
                .entityId(notification.entityId())
                .kind(SyncConflictKind.valueOf(notification.kind().name()))
                .baseSha(notification.baseSha())
                .oursSha(notification.oursSha())
                .theirsSha(notification.theirsSha())
                .status(STATUS_OPEN)
                .build();
        syncConflictRepository.save(entity);
    }
}
