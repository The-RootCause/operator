package com.platform.application.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.application.config.KbUploadsProperties;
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
import com.platform.sync.ConfigFileParser;
import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedKbSource;
import com.platform.sync.ParsedKnowledgeBase;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.git.GitFileContent;
import com.platform.sync.git.GitProviderPort;
import com.platform.sync.git.GitProviderRegistry;
import com.platform.sync.git.GitRepoRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Garbage collector for the content-addressed knowledge base upload blobs
 * ({@code <uploads>/blobs/<projectId>/<sha256>}, see {@link KbUploadStorageService}), which nothing
 * else ever deletes (docs/retrieval.md "Uploaded files").
 *
 * <p>A blob is deleted only when <b>all</b> of these hold:
 * <ol>
 *   <li>no {@code kb_sources} row of any knowledge base in any environment of the project has its
 *       sha256 as {@code checksum};</li>
 *   <li>no gitless merge base ({@code environment_merge_bases}) of a knowledge base in the project
 *       mentions it;</li>
 *   <li>no {@code knowledge/<slug>/kb.yaml} on any environment branch declares it — read through
 *       {@link GitProviderPort} at {@link GitRefs#provider}/{@link GitRefs#repo}, i.e. the git host
 *       for a repo-backed project and the virtual repository for a gitless one, parsed through the
 *       definition registry;</li>
 *   <li>its file is older than the grace period ({@code kb.uploads.blob-gc.grace-period}, default
 *       7 days), which covers an upload whose blob is written before its source row commits.</li>
 * </ol>
 * Fail-safe: a project is skipped entirely (nothing deleted) when any branch can't be read or a
 * kb.yaml can't be fetched, or when one of its knowledge bases has a change pending in a pull
 * request (the PR branch may declare an upload no environment branch has yet). Directories whose
 * name isn't a project id, and files whose name isn't a sha256, are never touched. The project
 * directory of a deleted project has no references left, so its blobs go once out of grace.
 *
 * <p>Runs daily ({@code kb.uploads.blob-gc.cron}, default 03:30) unless
 * {@code kb.uploads.blob-gc.enabled=false}; {@code GET /api/v1/projects/{projectId}/upload-blobs/gc-report}
 * is the per-project dry run.
 */
@Service
public class UploadBlobGarbageCollector {

    private static final Logger log = LoggerFactory.getLogger(UploadBlobGarbageCollector.class);
    private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");
    /** A sha256 anywhere in free text (kb.yaml, merge base JSON): 64 hex digits not part of a longer run. */
    private static final Pattern SHA256_IN_TEXT = Pattern.compile("(?<![0-9a-fA-F])[0-9a-fA-F]{64}(?![0-9a-fA-F])");

    /** One project's blob directory. {@code deletable} lists the sha256s that are (dry run) or were deleted. */
    public record ProjectBlobReport(UUID projectId, int blobs, int referenced, int withinGracePeriod,
                                    List<String> deletable, long deletableBytes, boolean deleted, String skippedReason) {
    }

    public record UploadBlobGcReport(boolean dryRun, Instant ranAt, String gracePeriod, List<ProjectBlobReport> projects) {
    }

    private final KbUploadStorageService storage;
    private final ProjectRepository projectRepository;
    private final EnvironmentRepository environmentRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KbSourceRepository kbSourceRepository;
    private final EnvironmentMergeBaseRepository mergeBaseRepository;
    private final GitProviderRegistry gitProviderRegistry;
    private final ConfigFileParser configFileParser;
    private final Duration gracePeriod;
    private final boolean enabled;
    private Clock clock = Clock.systemUTC();

    public UploadBlobGarbageCollector(KbUploadStorageService storage, ProjectRepository projectRepository,
                                      EnvironmentRepository environmentRepository,
                                      KnowledgeBaseRepository knowledgeBaseRepository,
                                      KbSourceRepository kbSourceRepository,
                                      EnvironmentMergeBaseRepository mergeBaseRepository,
                                      GitProviderRegistry gitProviderRegistry, ConfigFileParser configFileParser,
                                      KbUploadsProperties properties) {
        Duration gracePeriod = properties.blobGc().gracePeriod();
        this.storage = storage;
        this.projectRepository = projectRepository;
        this.environmentRepository = environmentRepository;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
        this.kbSourceRepository = kbSourceRepository;
        this.mergeBaseRepository = mergeBaseRepository;
        this.gitProviderRegistry = gitProviderRegistry;
        this.configFileParser = configFileParser;
        if (gracePeriod == null || gracePeriod.isNegative()) {
            throw new IllegalArgumentException("kb.uploads.blob-gc.grace-period must not be negative");
        }
        this.gracePeriod = gracePeriod;
        this.enabled = properties.blobGc().enabled();
    }

    /** Test hook: the "now" the grace period is measured from. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    @Scheduled(cron = "${kb.uploads.blob-gc.cron:0 30 3 * * *}")
    public void scheduledRun() {
        if (!enabled) {
            return;
        }
        try {
            UploadBlobGcReport report = collectAll(false);
            int deleted = report.projects().stream().filter(ProjectBlobReport::deleted)
                    .mapToInt(p -> p.deletable().size()).sum();
            long skipped = report.projects().stream().filter(p -> p.skippedReason() != null).count();
            log.info("Upload blob GC: {} blob(s) deleted across {} project dir(s), {} skipped",
                    deleted, report.projects().size(), skipped);
        } catch (RuntimeException e) {
            log.warn("Upload blob GC failed: {}", e.toString(), e);
        }
    }

    /** Every project directory under {@code blobs/}. */
    public UploadBlobGcReport collectAll(boolean dryRun) {
        List<ProjectBlobReport> reports = new ArrayList<>();
        Path blobsRoot = storage.uploadsRoot().resolve(KbUploadStorageService.BLOBS_DIR);
        if (Files.isDirectory(blobsRoot, LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> dirs = Files.newDirectoryStream(blobsRoot)) {
                for (Path dir : dirs) {
                    UUID projectId = parseUuid(dir.getFileName().toString());
                    if (projectId != null && Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                        reports.add(collect(projectId, dryRun));
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("Could not list upload blobs: " + e.getMessage(), e);
            }
        }
        return new UploadBlobGcReport(dryRun, clock.instant(), gracePeriod.toString(), reports);
    }

    /** One project; {@code dryRun} only reports. Unknown project ids are fine (an orphaned blob dir). */
    public ProjectBlobReport collect(UUID projectId, boolean dryRun) {
        Path dir = storage.uploadsRoot().resolve(KbUploadStorageService.BLOBS_DIR).resolve(projectId.toString()).normalize();
        List<Blob> blobs = listBlobs(dir);
        if (blobs.isEmpty()) {
            return new ProjectBlobReport(projectId, 0, 0, 0, List.of(), 0, false, null);
        }
        Set<String> references;
        try {
            references = references(projectId);
        } catch (SkipProject skip) {
            log.info("Upload blob GC skips project {}: {}", projectId, skip.getMessage());
            return new ProjectBlobReport(projectId, blobs.size(), 0, 0, List.of(), 0, false, skip.getMessage());
        }
        Instant cutoff = clock.instant().minus(gracePeriod);
        int referenced = 0;
        int recent = 0;
        List<String> deletable = new ArrayList<>();
        long bytes = 0;
        for (Blob blob : blobs) {
            if (references.contains(blob.sha256())) {
                referenced++;
            } else if (!blob.modifiedAt().isBefore(cutoff)) {
                recent++;
            } else {
                deletable.add(blob.sha256());
                bytes += blob.size();
            }
        }
        if (!dryRun) {
            for (Iterator<String> it = deletable.iterator(); it.hasNext(); ) {
                String sha = it.next();
                if (!delete(dir.resolve(sha), cutoff)) {
                    it.remove();
                }
            }
            if (!deletable.isEmpty()) {
                log.info("Upload blob GC deleted {} unreferenced blob(s) of project {}", deletable.size(), projectId);
            }
        }
        return new ProjectBlobReport(projectId, blobs.size(), referenced, recent, List.copyOf(deletable), bytes,
                !dryRun && !deletable.isEmpty(), null);
    }

    /** Every sha256 the project still references. Throws {@link SkipProject} when that can't be known for sure. */
    Set<String> references(UUID projectId) {
        Set<String> refs = new HashSet<>();
        List<EnvironmentEntity> environments = environmentRepository.findByProjectId(projectId);
        List<UUID> environmentIds = environments.stream().map(EnvironmentEntity::getId).toList();
        List<KnowledgeBaseEntity> knowledgeBases = environmentIds.isEmpty()
                ? List.of() : knowledgeBaseRepository.findByEnvironmentIdIn(environmentIds);
        for (KnowledgeBaseEntity kb : knowledgeBases) {
            if (kb.getPendingPrUrl() != null && !kb.getPendingPrUrl().isBlank()) {
                throw new SkipProject("knowledge base " + kb.getSlug() + " has a change pending in a pull request");
            }
            for (KbSourceEntity source : kbSourceRepository.findByKnowledgeBaseId(kb.getId())) {
                addIfSha(refs, source.getChecksum());
            }
        }
        for (UUID environmentId : environmentIds) {
            for (EnvironmentMergeBaseEntity base : mergeBaseRepository.findByChildEnvironmentId(environmentId)) {
                if (isKnowledgeBasePath(base.getPath())) {
                    collectShas(base.getContent(), refs);
                }
            }
        }
        Optional<ProjectEntity> project = projectRepository.findById(projectId);
        if (project.isPresent()) {
            addDeclaredInGit(project.get(), environments, refs);
        }
        return refs;
    }

    private void addDeclaredInGit(ProjectEntity project, List<EnvironmentEntity> environments, Set<String> refs) {
        GitProviderPort port;
        try {
            port = gitProviderRegistry.forProvider(GitRefs.provider(project));
        } catch (RuntimeException e) {
            throw new SkipProject("no git provider adapter for " + GitRefs.provider(project));
        }
        GitRepoRef repo = GitRefs.repo(project);
        for (EnvironmentEntity environment : environments) {
            String branch = environment.getBranchName();
            List<String> paths;
            try {
                paths = port.listTrackedFiles(repo, branch);
            } catch (RuntimeException e) {
                throw new SkipProject("could not list branch " + branch + ": " + e.getMessage());
            }
            for (String path : paths) {
                if (!isKnowledgeBasePath(path)) {
                    continue;
                }
                Optional<GitFileContent> content;
                try {
                    content = port.getFileContent(repo, path, branch);
                } catch (RuntimeException e) {
                    throw new SkipProject("could not read " + path + " on " + branch + ": " + e.getMessage());
                }
                content.ifPresent(file -> addDeclared(path, file.content(), refs));
            }
        }
    }

    /** The parsed {@code sources:} sha256s, plus any sha256-shaped token in the text (a file the parser rejects still counts). */
    private void addDeclared(String path, String yaml, Set<String> refs) {
        try {
            ParsedEntity parsed = configFileParser.parse(path, yaml);
            if (parsed instanceof ParsedKnowledgeBase kb && kb.sources() != null) {
                for (ParsedKbSource source : kb.sources()) {
                    addIfSha(refs, source.sha256());
                }
            }
        } catch (RuntimeException e) {
            log.debug("Upload blob GC: {} does not parse ({}); scanning it as text", path, e.getMessage());
        }
        collectShas(yaml, refs);
    }

    private static boolean isKnowledgeBasePath(String path) {
        return path != null && DefinitionKinds.forPath(path).filter(k -> k == DefinitionKinds.KNOWLEDGE_BASE).isPresent();
    }

    private static void collectShas(JsonNode node, Set<String> refs) {
        if (node == null) {
            return;
        }
        if (node.isTextual()) {
            collectShas(node.asText(), refs);
        } else if (node.isContainerNode()) {
            for (Iterator<Map.Entry<String, JsonNode>> fields = node.fields(); fields.hasNext(); ) {
                Map.Entry<String, JsonNode> field = fields.next();
                collectShas(field.getKey(), refs);
                collectShas(field.getValue(), refs);
            }
            if (node.isArray()) {
                node.forEach(child -> collectShas(child, refs));
            }
        }
    }

    private static void collectShas(String text, Set<String> refs) {
        if (text == null) {
            return;
        }
        Matcher matcher = SHA256_IN_TEXT.matcher(text);
        while (matcher.find()) {
            refs.add(matcher.group().toLowerCase(Locale.ROOT));
        }
    }

    private static void addIfSha(Set<String> refs, String value) {
        if (value != null) {
            String normalized = value.trim().toLowerCase(Locale.ROOT);
            if (SHA256.matcher(normalized).matches()) {
                refs.add(normalized);
            }
        }
    }

    private record Blob(String sha256, Instant modifiedAt, long size) {
    }

    private List<Blob> listBlobs(Path dir) {
        List<Blob> blobs = new ArrayList<>();
        if (!dir.startsWith(storage.uploadsRoot()) || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return blobs;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                if (!SHA256.matcher(name).matches()) {
                    continue; // temp files of an in-flight write, anything foreign
                }
                BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attrs.isRegularFile()) {
                    blobs.add(new Blob(name, attrs.lastModifiedTime().toInstant(), attrs.size()));
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not list upload blobs in " + dir + ": " + e.getMessage(), e);
        }
        return blobs;
    }

    /** Deletes one blob after re-checking it is still a regular file past the cutoff. */
    private boolean delete(Path blob, Instant cutoff) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(blob, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile() || !attrs.lastModifiedTime().toInstant().isBefore(cutoff)) {
                return false;
            }
            return Files.deleteIfExists(blob);
        } catch (IOException e) {
            log.warn("Could not delete upload blob {}: {}", blob, e.getMessage());
            return false;
        }
    }

    private static UUID parseUuid(String value) {
        try {
            UUID id = UUID.fromString(value);
            return id.toString().equals(value) ? id : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The project's references can't be fully determined: delete nothing there. */
    static final class SkipProject extends RuntimeException {
        SkipProject(String message) {
            super(message);
        }
    }
}
