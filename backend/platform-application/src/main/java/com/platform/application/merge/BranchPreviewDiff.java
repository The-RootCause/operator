package com.platform.application.merge;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.gitless.DefinitionDocuments;
import com.platform.application.merge.gitless.GitlessDiffService;
import com.platform.application.merge.gitless.GitlessPreviewMapper;
import com.platform.domain.GitProvider;
import com.platform.sync.definition.DefinitionKind;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The field-level detail of a git merge preview, from the same document model as the gitless
 * engine ({@link DefinitionDocuments}): for every definition the source branch changed (the host's
 * compare), its canonical document on the target branch vs. the source branch, as
 * {@link MergePreviewEntry} rows ({@code ADDED} / {@code MODIFIED} / {@code DELETED}, field and
 * relation-entry changes). Conflicts stay the git host's call (the preview's {@code diverged} /
 * {@code autoMergeable}), so no entry is a {@code CONFLICT}.
 */
@Component
public class BranchPreviewDiff {

    private final GitProviderRegistry providers;
    private final DefinitionDocuments documents;

    public BranchPreviewDiff(GitProviderRegistry providers, DefinitionDocuments documents) {
        this.providers = providers;
        this.documents = documents;
    }

    public List<MergePreviewEntry> entries(GitProvider provider, GitRepoRef repo, String sourceBranch, String targetBranch,
                                           List<String> changedFiles) {
        GitProviderPort port = providers.forProvider(provider);
        Set<String> primaries = new LinkedHashSet<>();
        for (String path : changedFiles == null ? List.<String>of() : changedFiles) {
            DefinitionKinds.forPath(path).ifPresent(kind -> primaries.add(kind.primaryPath(path)));
        }
        List<MergePreviewEntry> out = new ArrayList<>();
        Map<String, List<String>> trackedCache = new LinkedHashMap<>();
        for (String primary : primaries) {
            DefinitionKind kind = DefinitionKinds.forPath(primary).orElseThrow();
            JsonNode source = document(port, repo, sourceBranch, primary, kind, trackedCache);
            JsonNode target = document(port, repo, targetBranch, primary, kind, trackedCache);
            if (source == null && target == null || source != null && target != null && GitlessDiffService.sameContent(source, target)) {
                continue;
            }
            String action = source == null ? "DELETED" : target == null ? "ADDED" : "MODIFIED";
            out.add(new MergePreviewEntry(kind.snapshotType().toLowerCase(Locale.ROOT), kind.slugOf(primary), action, false,
                    GitlessPreviewMapper.changes(target, source), List.of()));
        }
        return out;
    }

    private JsonNode document(GitProviderPort port, GitRepoRef repo, String branch, String primary, DefinitionKind kind,
                              Map<String, List<String>> trackedCache) {
        Map<String, String> files = new LinkedHashMap<>();
        port.getFileContent(repo, primary, branch).ifPresent(c -> files.put(primary, c.content()));
        if (files.isEmpty()) {
            return null;
        }
        if (!kind.yaml()) {
            for (String path : trackedCache.computeIfAbsent(branch, b -> port.listTrackedFiles(repo, b))) {
                if (!path.equals(primary) && kind.matches(path) && kind.primaryPath(path).equals(primary)) {
                    port.getFileContent(repo, path, branch).ifPresent(c -> files.put(path, c.content()));
                }
            }
        }
        try {
            return documents.definition(primary, files).document();
        } catch (RuntimeException e) {
            return null; // a file that does not parse has no document to compare
        }
    }
}
