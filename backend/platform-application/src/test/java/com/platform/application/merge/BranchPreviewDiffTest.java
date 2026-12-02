package com.platform.application.merge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.gitless.DefinitionDocuments;
import com.platform.domain.GitProvider;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import com.platform.sync.parsing.YamlConfigFileParser;
import com.platform.sync.serialize.YamlEntitySerializer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Git merge previews get the same field-level entries as gitless ones, from the branches' documents. */
class BranchPreviewDiffTest {

    @Test
    void changedDefinitionsBecomeFieldLevelEntries() {
        GitProviderPort port = mock(GitProviderPort.class);
        when(port.provider()).thenReturn(GitProvider.GITEA);
        GitRepoRef repo = new GitRepoRef("team", "agents");
        Map<String, Map<String, String>> branches = Map.of(
                "feature", Map.of(
                        "agents/helper/agent.yaml", "id: a-1\nname: Helper\ninstructions: New wording.\ntools:\n  lookup: {}\n  search: {}\n",
                        "tools/search/tool.yaml", "id: t-2\ndescription: Search\nkind: HTTP\n",
                        "variables.yaml", "variables:\n  API_URL:\n    type: string\n    secret: false\n"),
                "main", Map.of(
                        "agents/helper/agent.yaml", "id: a-9\nname: Helper\ninstructions: Old wording.\ntools:\n  lookup: {}\n",
                        "tools/old/tool.yaml", "id: t-1\ndescription: Old\nkind: HTTP\n"));
        when(port.getFileContent(any(), anyString(), anyString())).thenAnswer(inv -> Optional
                .ofNullable(branches.get(inv.<String>getArgument(2)).get(inv.<String>getArgument(1)))
                .map(content -> new GitFileContent(content, "sha")));
        when(port.listTrackedFiles(eq(repo), anyString())).thenAnswer(inv -> List.copyOf(branches.get(inv.<String>getArgument(1)).keySet()));
        BranchPreviewDiff diff = new BranchPreviewDiff(new GitProviderRegistry(List.of(port)),
                new DefinitionDocuments(new YamlConfigFileParser(), new YamlEntitySerializer(), new ObjectMapper()));

        List<MergePreviewEntry> entries = diff.entries(GitProvider.GITEA, repo, "feature", "main", List.of(
                "agents/helper/agent.yaml", "tools/search/tool.yaml", "tools/old/tool.yaml", "variables.yaml", "README.md"));

        assertThat(entries).extracting(MergePreviewEntry::entityType, MergePreviewEntry::slug, MergePreviewEntry::action)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("agent", "helper", "MODIFIED"),
                        org.assertj.core.groups.Tuple.tuple("tool", "search", "ADDED"),
                        org.assertj.core.groups.Tuple.tuple("tool", "old", "DELETED"),
                        org.assertj.core.groups.Tuple.tuple("variables", "variables", "ADDED"));
        // The differing ids are identity, not content: only the real changes are listed.
        assertThat(entries.get(0).changes()).extracting(MergePreviewEntry.FieldChange::path)
                .containsExactlyInAnyOrder("instructions", "tools/search");
    }
}
