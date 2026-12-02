package com.platform.application.gitprovider;

import com.platform.application.config.GitWebhooksProperties;
import com.platform.persistence.jpa.entity.ProjectEntity;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * On startup, idempotently ensures the push webhook of every existing Gitea/GitLab project (projects
 * connected before auto-registration existed, a changed {@code PLATFORM_GIT_WEBHOOK_BASE_URL}, a
 * hook deleted on the git host). Runs once on a daemon thread after {@link ApplicationReadyEvent},
 * so startup never waits on git API calls; best effort — every failure is logged and swallowed (a
 * missing secret is generated and stored by {@link GitWebhookRegistrationService}).
 *
 * <p>{@code platform.git-webhooks.register-on-startup} ({@code
 * PLATFORM_GIT_WEBHOOK_REGISTER_ON_STARTUP}, default true) turns it off; it is also skipped when the
 * callback base URL is blank. The Gradle test task disables it so ITs never reach a git host.
 */
@Component
public class GitWebhookStartupRegistrar {

    private static final Logger log = LoggerFactory.getLogger(GitWebhookStartupRegistrar.class);

    private final ProjectRepository projectRepository;
    private final GitWebhookRegistrationService registrationService;
    private final boolean enabled;

    public GitWebhookStartupRegistrar(ProjectRepository projectRepository,
                                      GitWebhookRegistrationService registrationService,
                                      GitWebhooksProperties properties) {
        this.projectRepository = projectRepository;
        this.registrationService = registrationService;
        this.enabled = properties.registerOnStartup();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        if (!enabled || !registrationService.isEnabled()) {
            log.debug("Startup push-webhook registration skipped (disabled or no callback base URL)");
            return;
        }
        Thread thread = new Thread(this::registerAll, "git-webhook-startup-registration");
        thread.setDaemon(true);
        thread.start();
    }

    /** Synchronous body of the startup pass. Never throws. @return how many projects were attempted */
    public int registerAll() {
        List<ProjectEntity> projects;
        try {
            projects = projectRepository.findAll().stream()
                    .filter(GitWebhookRegistrationService::supportsHookRegistration)
                    .toList();
        } catch (RuntimeException e) {
            log.warn("Startup push-webhook registration could not list projects: {}", e.getMessage());
            return 0;
        }
        int registered = 0;
        for (ProjectEntity project : projects) {
            try {
                if (registrationService.ensureWebhook(project).isPresent()) {
                    registered++;
                }
            } catch (RuntimeException e) { // ensureWebhook never throws; belt and braces
                log.warn("Startup push-webhook registration failed for project {}: {}", project.getId(), e.getMessage());
            }
        }
        if (!projects.isEmpty()) {
            log.info("Startup push-webhook registration: {}/{} Gitea/GitLab project(s) ensured",
                    registered, projects.size());
        }
        return projects.size();
    }
}
