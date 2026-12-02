package com.platform.application.gitwrite;

import com.platform.application.gitless.GitlessRepositoryService;
import com.platform.persistence.jpa.entity.EnvironmentVariableEntity;
import com.platform.persistence.jpa.entity.StateVariableDeclarationEntity;
import com.platform.persistence.jpa.entity.WebhookSubscriptionEntity;
import com.platform.persistence.jpa.repository.EnvironmentVariableRepository;
import com.platform.persistence.jpa.repository.StateVariableDeclarationRepository;
import com.platform.persistence.jpa.repository.WebhookSubscriptionRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

/**
 * Environment fork, the parts that are not a git branch:
 * <ul>
 *   <li>{@link #forkGitlessContent}: a gitless environment's definitions — its virtual repository's
 *       files copied into the new environment, the merge bases recorded and the copy indexed
 *       ({@link GitlessRepositoryService#fork}; the git equivalent is a branch + resync). A copied
 *       knowledge base starts un-ingested (vectors are never copied); an uploaded source's file is
 *       restored from the project's content-addressed blob by the sync.</li>
 *   <li>{@link #copyEnvironmentSettings}: variable values, state declarations and webhooks, for
 *       git-backed and gitless forks alike.</li>
 * </ul>
 */
@Service
public class EnvironmentForkService {

    private final GitlessRepositoryService gitlessRepositories;
    private final EnvironmentVariableRepository environmentVariableRepository;
    private final StateVariableDeclarationRepository stateVariableDeclarationRepository;
    private final WebhookSubscriptionRepository webhookSubscriptionRepository;

    public EnvironmentForkService(
            GitlessRepositoryService gitlessRepositories,
            EnvironmentVariableRepository environmentVariableRepository,
            StateVariableDeclarationRepository stateVariableDeclarationRepository,
            WebhookSubscriptionRepository webhookSubscriptionRepository) {
        this.gitlessRepositories = gitlessRepositories;
        this.environmentVariableRepository = environmentVariableRepository;
        this.stateVariableDeclarationRepository = stateVariableDeclarationRepository;
        this.webhookSubscriptionRepository = webhookSubscriptionRepository;
    }

    /** Gitless fork of every definition (see the class javadoc); run after {@link #copyEnvironmentSettings}. */
    public void forkGitlessContent(UUID sourceEnvironmentId, UUID targetEnvironmentId) {
        gitlessRepositories.fork(sourceEnvironmentId, targetEnvironmentId);
    }

    /**
     * Copies the environment's Postgres-only settings into a fork (the fork dialog promised
     * variables and webhooks, the fork copied neither, so every {@code {{vars.*}}}-using tool was
     * broken in the fork):
     * <ul>
     *   <li><b>Variables.</b> Plain values are copied. A <b>secret</b> is declared (same key, still
     *       secret) but its value is <b>not</b> copied (audit 0d): a fork — often a scratch or review
     *       environment — must not inherit production credentials. The copy has no value and is
     *       reported as {@code needsValue} until someone sets one.</li>
     *   <li><b>Declared state variables</b> ({@code state_variable_declarations}).</li>
     *   <li><b>Webhook subscriptions, copied DISABLED.</b> Same URL, event types and (encrypted)
     *       signing secret, but a fork must not start delivering events to the parent's receivers
     *       until someone turns the copy on deliberately.</li>
     * </ul>
     *
     * @return how many of each were copied: {@code {variables, stateVariables, webhooks}}
     */
    public int[] copyEnvironmentSettings(UUID sourceEnvironmentId, UUID targetEnvironmentId) {
        Instant now = Instant.now();
        int variables = 0;
        for (EnvironmentVariableEntity variable : environmentVariableRepository.findByEnvironmentId(sourceEnvironmentId)) {
            environmentVariableRepository.save(EnvironmentVariableEntity.builder()
                    .environmentId(targetEnvironmentId)
                    .key(variable.getKey())
                    .value(variable.isSecret() ? null : variable.getValue())
                    .secret(variable.isSecret())
                    .type(variable.getType())
                    .description(variable.getDescription())
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
            variables++;
        }
        int stateVariables = 0;
        for (StateVariableDeclarationEntity declaration : stateVariableDeclarationRepository.findByEnvironmentId(sourceEnvironmentId)) {
            stateVariableDeclarationRepository.save(StateVariableDeclarationEntity.builder()
                    .environmentId(targetEnvironmentId)
                    .key(declaration.getKey())
                    .type(declaration.getType())
                    .description(declaration.getDescription())
                    .defaultValue(declaration.getDefaultValue())
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
            stateVariables++;
        }
        int webhooks = 0;
        for (WebhookSubscriptionEntity webhook : webhookSubscriptionRepository.findByEnvironmentId(sourceEnvironmentId)) {
            webhookSubscriptionRepository.save(WebhookSubscriptionEntity.builder()
                    .environmentId(targetEnvironmentId)
                    .url(webhook.getUrl())
                    .secret(webhook.getSecret())
                    .eventTypes(webhook.getEventTypes())
                    .enabled(false)
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
            webhooks++;
        }
        return new int[] {variables, stateVariables, webhooks};
    }
}
