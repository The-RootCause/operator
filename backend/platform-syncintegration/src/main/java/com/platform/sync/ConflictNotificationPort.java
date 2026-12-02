package com.platform.sync;

/**
 * Implemented by the backend, called by {@code platform-github-sync}'s merge/semantic-diff
 * services whenever they raise a conflict that can't be auto-resolved.
 */
public interface ConflictNotificationPort {

    void notifyConflict(ConflictNotification notification);
}
