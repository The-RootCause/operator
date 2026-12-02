package com.platform.application.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.config.KbUploadsProperties;
import com.platform.application.config.TestProperties;
import com.platform.domain.GitProvider;
import com.platform.sync.parsing.YamlConfigFileParser;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.application.gitwrite.GitRefs;
import com.platform.persistence.jpa.entity.EnvironmentMergeBaseEntity;
import com.platform.persistence.jpa.entity.KbSourceEntity;
import com.platform.persistence.jpa.entity.KnowledgeBaseEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.EnvironmentMergeBaseRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KbSourceRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The upload blob GC deletes a blob only when nothing references it (kb_sources rows, gitless merge
 * bases, kb.yaml on every environment branch of the git host or the gitless virtual repository) and it is past the grace period; it skips a whole
 * project when references can't be determined.
 */
class UploadBlobGarbageCollectorTest {

    static final Instant NOW = Instant.parse("2030-01-20T03:30:00Z");
    static final ObjectMapper JSON = new ObjectMapper();

    @TempDir Path root;

    KbUploadStorageService storage;
    ProjectRepository projects = mock(ProjectRepository.class);
    EnvironmentRepository environments = mock(EnvironmentRepository.class);
    KnowledgeBaseRepository knowledgeBases = mock(KnowledgeBaseRepository.class);
    KbSourceRepository sources = mock(KbSourceRepository.class);
    EnvironmentMergeBaseRepository mergeBases = mock(EnvironmentMergeBaseRepository.class);
    GitProviderPort port = mock(GitProviderPort.class);
    GitProviderPort gitless = mock(GitProviderPort.class);
    UploadBlobGarbageCollector gc;

    UUID projectId = UUID.randomUUID();
    UUID mainEnv = UUID.randomUUID();
    UUID devEnv = UUID.randomUUID();
    UUID kbId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        storage = new KbUploadStorageService(TestProperties.bind(KbUploadsProperties.class, Map.of("dir", root.toString())), null, null);
        when(port.provider()).thenReturn(GitProvider.GITEA);
        when(gitless.provider()).thenReturn(GitProvider.GITLESS);
        gc = new UploadBlobGarbageCollector(storage, projects, environments, knowledgeBases, sources, mergeBases,
                new GitProviderRegistry(List.of(port, gitless)), new YamlConfigFileParser(),
                new KbUploadsProperties(root.toString(), new KbUploadsProperties.BlobGc(true, Duration.ofDays(7))));
        gc.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        when(projects.findById(projectId)).thenReturn(Optional.of(ProjectEntity.builder().id(projectId).build()));
        when(environments.findByProjectId(projectId)).thenReturn(List.of(
                EnvironmentEntity.builder().id(mainEnv).projectId(projectId).branchName("main").build(),
                EnvironmentEntity.builder().id(devEnv).projectId(projectId).branchName("dev").build()));
        when(knowledgeBases.findByEnvironmentIdIn(any())).thenReturn(List.of(
                KnowledgeBaseEntity.builder().id(kbId).environmentId(mainEnv).slug("faq").build()));
    }

    String blob(String content, Duration age) throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        String sha;
        try {
            sha = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        Path dir = root.resolve("blobs").resolve(projectId.toString());
        Files.createDirectories(dir);
        Path file = dir.resolve(sha);
        Files.write(file, bytes);
        Files.setLastModifiedTime(file, FileTime.from(NOW.minus(age)));
        return sha;
    }

    boolean exists(String sha) {
        return Files.exists(root.resolve("blobs").resolve(projectId.toString()).resolve(sha));
    }

    void sourceRow(String checksum) {
        when(sources.findByKnowledgeBaseId(kbId)).thenReturn(List.of(KbSourceEntity.builder().id(UUID.randomUUID())
                .knowledgeBaseId(kbId).sourceType("UPLOADED_OBJECT").uri("/x/a.pdf").checksum(checksum).build()));
    }

    @Test
    void gitlessProject_keepsReferencedAndRecentBlobs_deletesOnlyOldUnreferencedOnes() throws Exception {
        String inRow = blob("row", Duration.ofDays(30));
        String inMergeBase = blob("merge-base", Duration.ofDays(30));
        String recent = blob("recent", Duration.ofDays(2));
        String orphan = blob("orphan", Duration.ofDays(30));
        sourceRow(inRow.toUpperCase());
        when(mergeBases.findByChildEnvironmentId(devEnv)).thenReturn(List.of(
                EnvironmentMergeBaseEntity.builder().childEnvironmentId(devEnv).parentEnvironmentId(mainEnv)
                        .path("knowledge/faq/kb.yaml").content(JSON.readTree(
                        "{\"sources\":[{\"type\":\"upload\",\"name\":\"a.pdf\",\"sha256\":\"" + inMergeBase + "\"}]}")).build(),
                EnvironmentMergeBaseEntity.builder().childEnvironmentId(devEnv).parentEnvironmentId(mainEnv)
                        .path("agents/a/agent.yaml").content(JSON.readTree(
                        "{\"note\":\"" + orphan + "\"}")).build()));
        Files.writeString(root.resolve("blobs").resolve(projectId.toString()).resolve("tmp123.tmp"), "partial");

        UploadBlobGarbageCollector.ProjectBlobReport dry = gc.collect(projectId, true);
        assertThat(dry.blobs()).isEqualTo(4);
        assertThat(dry.referenced()).isEqualTo(2);
        assertThat(dry.withinGracePeriod()).isEqualTo(1);
        assertThat(dry.deletable()).containsExactly(orphan);
        assertThat(dry.deletableBytes()).isEqualTo("orphan".length());
        assertThat(dry.deleted()).isFalse();
        assertThat(exists(orphan)).as("a dry run deletes nothing").isTrue();

        UploadBlobGarbageCollector.ProjectBlobReport real = gc.collect(projectId, false);
        assertThat(real.deleted()).isTrue();
        assertThat(exists(orphan)).isFalse();
        assertThat(exists(inRow)).isTrue();
        assertThat(exists(inMergeBase)).isTrue();
        assertThat(exists(recent)).isTrue();
        assertThat(root.resolve("blobs").resolve(projectId.toString()).resolve("tmp123.tmp")).exists();
    }

    @Test
    void gitlessProject_keepsBlobsDeclaredInKbYamlOfTheVirtualRepository() throws Exception {
        String declaredOnDev = blob("declared", Duration.ofDays(30));
        String orphan = blob("orphan", Duration.ofDays(30));
        GitRepoRef virtualRepo = new GitRepoRef(GitRefs.GITLESS_OWNER, projectId.toString());
        when(gitless.listTrackedFiles(virtualRepo, "main")).thenReturn(List.of("agents/a/agent.yaml"));
        when(gitless.listTrackedFiles(virtualRepo, "dev")).thenReturn(List.of("knowledge/faq/kb.yaml"));
        when(gitless.getFileContent(virtualRepo, "knowledge/faq/kb.yaml", "dev")).thenReturn(Optional.of(
                new GitFileContent("id: kb-1\nsources:\n- type: upload\n  name: a.pdf\n  sha256: " + declaredOnDev + "\n", "abc")));

        UploadBlobGarbageCollector.ProjectBlobReport report = gc.collect(projectId, false);

        assertThat(report.skippedReason()).isNull();
        assertThat(exists(declaredOnDev)).isTrue();
        assertThat(exists(orphan)).isFalse();
        org.mockito.Mockito.verify(port, org.mockito.Mockito.never()).listTrackedFiles(any(GitRepoRef.class), anyString());
    }

    @Test
    void gitlessProject_unreadableVirtualBranchSkipsTheWholeProject() throws Exception {
        String orphan = blob("orphan", Duration.ofDays(30));
        when(gitless.listTrackedFiles(any(GitRepoRef.class), anyString())).thenThrow(new IllegalStateException("no such environment"));

        UploadBlobGarbageCollector.ProjectBlobReport report = gc.collect(projectId, false);

        assertThat(report.skippedReason()).contains("no such environment");
        assertThat(exists(orphan)).isTrue();
    }

    @Test
    void repoBackedProject_keepsBlobsDeclaredInKbYamlOnAnyEnvironmentBranch() throws Exception {
        when(projects.findById(projectId)).thenReturn(Optional.of(ProjectEntity.builder().id(projectId)
                .gitProvider(GitProvider.GITEA).githubRepoOwner("example-org").githubRepoName("agents").build()));
        String declaredOnDev = blob("declared", Duration.ofDays(30));
        String orphan = blob("orphan", Duration.ofDays(30));
        when(port.listTrackedFiles(any(GitRepoRef.class), eq("main"))).thenReturn(List.of("agents/a/agent.yaml"));
        when(port.listTrackedFiles(any(GitRepoRef.class), eq("dev"))).thenReturn(List.of("knowledge/faq/kb.yaml"));
        when(port.getFileContent(any(GitRepoRef.class), eq("knowledge/faq/kb.yaml"), eq("dev"))).thenReturn(Optional.of(
                new GitFileContent("id: kb-1\nsources:\n- type: upload\n  name: a.pdf\n  sha256: " + declaredOnDev + "\n", "abc")));

        UploadBlobGarbageCollector.ProjectBlobReport report = gc.collect(projectId, false);

        assertThat(report.skippedReason()).isNull();
        assertThat(exists(declaredOnDev)).isTrue();
        assertThat(exists(orphan)).isFalse();
    }

    @Test
    void unreadableBranchSkipsTheWholeProject() throws Exception {
        when(projects.findById(projectId)).thenReturn(Optional.of(ProjectEntity.builder().id(projectId)
                .gitProvider(GitProvider.GITEA).githubRepoOwner("example-org").githubRepoName("agents").build()));
        String orphan = blob("orphan", Duration.ofDays(30));
        when(port.listTrackedFiles(any(GitRepoRef.class), anyString())).thenThrow(new IllegalStateException("host down"));

        UploadBlobGarbageCollector.ProjectBlobReport report = gc.collect(projectId, false);

        assertThat(report.skippedReason()).contains("host down");
        assertThat(report.deletable()).isEmpty();
        assertThat(exists(orphan)).isTrue();
    }

    @Test
    void pendingPullRequestSkipsTheWholeProject() throws Exception {
        when(knowledgeBases.findByEnvironmentIdIn(any())).thenReturn(List.of(KnowledgeBaseEntity.builder().id(kbId)
                .environmentId(mainEnv).slug("faq").pendingPrUrl("https://git.example.test/pr/1").build()));
        String orphan = blob("orphan", Duration.ofDays(30));

        assertThat(gc.collect(projectId, false).skippedReason()).contains("pull request");
        assertThat(exists(orphan)).isTrue();
    }

    @Test
    void collectAll_coversEveryProjectDirAndIgnoresForeignDirectories() throws Exception {
        String orphan = blob("orphan", Duration.ofDays(30));
        Files.createDirectories(root.resolve("blobs").resolve("not-a-project"));
        UUID deletedProject = UUID.randomUUID();
        Path goneDir = root.resolve("blobs").resolve(deletedProject.toString());
        Files.createDirectories(goneDir);
        Path gone = goneDir.resolve("a".repeat(64));
        Files.writeString(gone, "x");
        Files.setLastModifiedTime(gone, FileTime.from(NOW.minus(Duration.ofDays(30))));

        UploadBlobGarbageCollector.UploadBlobGcReport report = gc.collectAll(false);

        assertThat(report.projects()).extracting(UploadBlobGarbageCollector.ProjectBlobReport::projectId)
                .containsExactlyInAnyOrder(projectId, deletedProject);
        assertThat(exists(orphan)).isFalse();
        assertThat(gone).doesNotExist();
        assertThat(root.resolve("blobs").resolve("not-a-project")).exists();
    }

    @Test
    void disabledScheduleDoesNothing() throws Exception {
        UploadBlobGarbageCollector off = new UploadBlobGarbageCollector(storage, projects, environments, knowledgeBases,
                sources, mergeBases, new GitProviderRegistry(List.of(port, gitless)), new YamlConfigFileParser(),
                new KbUploadsProperties(root.toString(), new KbUploadsProperties.BlobGc(false, Duration.ofDays(7))));
        off.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        String orphan = blob("orphan", Duration.ofDays(30));
        off.scheduledRun();
        assertThat(exists(orphan)).isTrue();
        gc.scheduledRun();
        assertThat(exists(orphan)).isFalse();
    }
}
