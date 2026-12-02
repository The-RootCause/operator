package com.platform.sync.webhook;

import com.platform.sync.ChangeOrigin;
import com.platform.sync.EnvironmentSyncListener;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import com.platform.sync.parsing.YamlConfigFileParser;
import com.platform.sync.write.CorrelationTrailer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Given a push webhook event from any provider (GitHub, Gitea, GitLab — see {@link PushEvent}),
 * resolves which environment(s) track the pushed branch, works out which tracked config files
 * changed, and hands the update off to the backend's {@link EnvironmentSyncListener}, which does
 * the actual re-parse + Postgres upsert.
 *
 * <p><b>Provider-neutral.</b> The changed-file set comes from the push payload itself when the
 * provider's parser could list it completely (Gitea/GitLab payloads carry per-commit
 * added/modified/removed lists), otherwise from {@code GitProviderPort.compareRefs} resolved via
 * {@link GitProviderRegistry} off {@link PushEvent#provider()} (GitHub's adapter wraps the exact
 * Compare API call this class used to make directly). If neither works (e.g. a truncated GitLab
 * payload: GitLab's adapter has no compare implementation), the listener is asked for a full-tree
 * resync of the environment instead. The first push of a brand-new branch ({@link
 * PushEvent#isInitialPush()}) also gets a full resync: there is no previous head to diff against.
 * The correlation trailer is parsed from the payload's head
 * commit message.
 *
 * <p>This is a synchronous, in-request call from the webhook handler, not a queued/async inbox.
 * A durable ingestion pipeline (broker, retry/backoff, inbox table) is a documented follow-up.
 */
public class BranchSyncCoordinator {

    private static final Logger log = LoggerFactory.getLogger(BranchSyncCoordinator.class);

    private final EnvironmentLookup environmentLookup;
    private final EnvironmentSyncListener syncListener;
    private final GitProviderRegistry gitProviderRegistry;

    public BranchSyncCoordinator(EnvironmentLookup environmentLookup, EnvironmentSyncListener syncListener,
                                  GitProviderRegistry gitProviderRegistry) {
        this.environmentLookup = environmentLookup;
        this.syncListener = syncListener;
        this.gitProviderRegistry = gitProviderRegistry;
    }

    public void handlePush(PushEvent event) {
        if (event.deleted() || PushEvent.isZeroSha(event.afterSha())) {
            return;
        }
        List<UUID> environmentIds = environmentLookup.findEnvironmentIds(
                event.provider(), event.repoOwner(), event.repoName(), event.branch());
        if (environmentIds.isEmpty()) {
            // this branch isn't tracked as an environment; nothing to sync
            log.debug("{} push to {}/{}@{}{} — no environment tracks it, ignored", event.provider(),
                    event.repoOwner(), event.repoName(), event.branch(),
                    event.isInitialPush() ? " (new branch)" : "");
            return;
        }

        // The first push of a brand-new branch has no "before" to diff against, so the whole
        // tracked tree is (re)read, same as when the changed files can't be determined.
        Optional<List<String>> changedConfigFiles = event.isInitialPush()
                ? Optional.empty()
                : changedTrackedFiles(event);

        if (changedConfigFiles.isEmpty()) {
            for (UUID environmentId : environmentIds) {
                syncListener.onBranchFullResyncRequested(environmentId, event.afterSha());
            }
            return;
        }

        UUID correlationId = Optional.ofNullable(event.headCommitMessage())
                .flatMap(CorrelationTrailer::parse)
                .orElse(null);

        ChangeOrigin origin = new ChangeOrigin(
                event.beforeSha(),
                changedConfigFiles.get(),
                correlationId,
                correlationId == null
        );

        for (UUID environmentId : environmentIds) {
            syncListener.onBranchUpdated(environmentId, event.afterSha(), origin);
        }
    }

    /** Empty when the changed-file set can't be determined (caller falls back to a full resync). */
    private Optional<List<String>> changedTrackedFiles(PushEvent event) {
        List<String> allChanged = event.payloadChangedFiles();
        if (allChanged == null) {
            try {
                allChanged = gitProviderRegistry.forProvider(event.provider())
                        .compareRefs(new GitRepoRef(event.repoOwner(), event.repoName()),
                                event.beforeSha(), event.afterSha())
                        .changedFilePaths();
            } catch (UnsupportedOperationException e) {
                log.info("{} has no compare API here and the push payload's file list was incomplete; "
                        + "falling back to a full resync of {}/{}@{}", event.provider(),
                        event.repoOwner(), event.repoName(), event.branch());
                return Optional.empty();
            }
        }
        LinkedHashSet<String> tracked = new LinkedHashSet<>();
        for (String path : allChanged) {
            if (path != null && YamlConfigFileParser.isConfigFilePath(path)) {
                tracked.add(path);
            }
        }
        return Optional.of(List.copyOf(tracked));
    }
}
