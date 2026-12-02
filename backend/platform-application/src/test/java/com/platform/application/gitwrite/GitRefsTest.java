package com.platform.application.gitwrite;

import com.platform.domain.GitProvider;
import com.platform.persistence.jpa.entity.EnvironmentEntity;
import com.platform.persistence.jpa.entity.ProjectEntity;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link GitRefs#protectedWrites}: the single gate every UI definition write asks before writing. */
class GitRefsTest {

    private static final ProjectEntity GIT = ProjectEntity.builder().id(UUID.randomUUID())
            .gitProvider(GitProvider.GITEA).githubRepoOwner("owner").githubRepoName("repo").build();
    private static final ProjectEntity GITLESS = ProjectEntity.builder().id(UUID.randomUUID()).build();

    private static EnvironmentEntity environment(boolean isProtected) {
        return EnvironmentEntity.builder().id(UUID.randomUUID()).name("production").branchName("production")
                .isProtected(isProtected).build();
    }

    @Test
    void openEnvironmentsWriteDirectly() {
        assertFalse(GitRefs.protectedWrites(GIT, environment(false)));
        assertFalse(GitRefs.protectedWrites(GITLESS, environment(false)));
    }

    @Test
    void protectedGitEnvironmentProposesAPullRequest() {
        assertTrue(GitRefs.protectedWrites(GIT, environment(true)));
    }

    @Test
    void protectedGitlessEnvironmentRefusesTheWrite() {
        EnvironmentEntity production = environment(true);

        ProtectedEnvironmentException refused = assertThrows(ProtectedEnvironmentException.class,
                () -> GitRefs.protectedWrites(GITLESS, production));
        assertEquals(production.getId(), refused.environmentId());
        assertTrue(refused.getMessage().contains("changes arrive only by merging another environment into it"));
    }
}
