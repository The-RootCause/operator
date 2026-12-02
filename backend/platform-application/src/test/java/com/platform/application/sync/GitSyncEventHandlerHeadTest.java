package com.platform.application.sync;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.audit.AuditService;
import com.platform.domain.GitProvider;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.sync.ChangeOrigin;
import com.platform.sync.ConfigFileParser;
import com.platform.sync.ParsedEntity;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A push webhook syncs the pushed paths at the branch's current head. Deliveries are asynchronous
 * and can arrive after the platform wrote (and anchored its rows to) a newer commit; reading the
 * push's own, older commit put an outdated blob sha back on the row and every following edit of that
 * definition answered 409 STALE_BASE (reproduced against the bundled Gitea).
 */
class GitSyncEventHandlerHeadTest {

    private static final String PATH = "agents/oracle/agent.yaml";
    private static final UUID ENV = UUID.randomUUID();

    private GitProviderPort port;
    private ConfigFileParser parser;
    private ConfigEntityUpsertService upserts;
    private EnvironmentEntity environment;
    private GitSyncEventHandler handler;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        UUID projectId = UUID.randomUUID();
        environment = EnvironmentEntity.builder().id(ENV).projectId(projectId).name("main").branchName("main").build();
        ProjectEntity project = ProjectEntity.builder().id(projectId).organizationId(UUID.randomUUID())
                .gitProvider(GitProvider.GITEA).githubRepoOwner("bot").githubRepoName("repo").build();
        EnvironmentRepository environments = mock(EnvironmentRepository.class);
        ProjectRepository projects = mock(ProjectRepository.class);
        when(environments.findById(ENV)).thenReturn(Optional.of(environment));
        when(projects.findById(projectId)).thenReturn(Optional.of(project));

        port = mock(GitProviderPort.class);
        when(port.provider()).thenReturn(GitProvider.GITEA);
        GitProviderRegistry registry = new GitProviderRegistry(List.of(port));
        parser = mock(ConfigFileParser.class);
        when(parser.parse(anyString(), anyString(), any(Map.class))).thenAnswer(inv -> {
            ParsedEntity parsed = mock(ParsedEntity.class);
            when(parsed.filePath()).thenReturn(inv.getArgument(0));
            return parsed;
        });
        upserts = mock(ConfigEntityUpsertService.class);
        handler = new GitSyncEventHandler(environments, projects, registry, parser, upserts,
                mock(AuditService.class), new ObjectMapper(), mock(ObjectProvider.class));
    }

    private void fileAt(String sha, String content) {
        when(port.getFileContent(any(GitRepoRef.class), eq(PATH), eq(sha)))
                .thenReturn(Optional.of(new GitFileContent(content, "blob-" + sha)));
    }

    private static ChangeOrigin push(String before) {
        return new ChangeOrigin(before, List.of(PATH), null, true);
    }

    @Test
    void aLateDeliveryAppliesTheBranchHeadNotItsOwnOlderCommit() {
        fileAt("c1", "old");
        fileAt("c2", "new");
        when(port.branchHeadCommitSha(any(GitRepoRef.class), eq("main"))).thenReturn(Optional.of("c2"));

        handler.onBranchUpdated(ENV, "c1", push("c0"));

        verify(parser).parse(eq(PATH), eq("new"), any());
        verify(parser, never()).parse(eq(PATH), eq("old"), any());
        verify(upserts).upsertAll(eq(ENV), anyList(), eq("c2"));
        assertThat(environment.getHeadCommitSha()).isEqualTo("c2");
    }

    @Test
    void aHeadThatMovesWhileReadingIsReadAgain() {
        fileAt("c1", "first");
        fileAt("c2", "second");
        when(port.branchHeadCommitSha(any(GitRepoRef.class), eq("main")))
                .thenReturn(Optional.of("c1"), Optional.of("c2"), Optional.of("c2"));

        handler.onBranchUpdated(ENV, "c1", push("c0"));

        verify(parser).parse(eq(PATH), eq("second"), any());
        verify(upserts).upsertAll(eq(ENV), anyList(), eq("c2"));
        assertThat(environment.getHeadCommitSha()).isEqualTo("c2");
    }

    @Test
    void withoutAReadableHeadThePushCommitIsUsed() {
        fileAt("c1", "only");
        when(port.branchHeadCommitSha(any(GitRepoRef.class), eq("main"))).thenThrow(new IllegalStateException("down"));

        handler.onBranchUpdated(ENV, "c1", push("c0"));

        verify(parser).parse(eq(PATH), eq("only"), any());
        verify(upserts).upsertAll(eq(ENV), anyList(), eq("c1"));
    }

    @Test
    void aFileDeletedSinceThePushIsRemoved() {
        fileAt("c1", "exists-then");
        when(port.getFileContent(any(GitRepoRef.class), eq(PATH), eq("c2"))).thenReturn(Optional.empty());
        when(port.branchHeadCommitSha(any(GitRepoRef.class), eq("main"))).thenReturn(Optional.of("c2"));

        handler.onBranchUpdated(ENV, "c1", push("c0"));

        verify(upserts).deleteIfExists(ENV, PATH);
        verify(parser, never()).parse(eq(PATH), eq("exists-then"), any());
    }
}
