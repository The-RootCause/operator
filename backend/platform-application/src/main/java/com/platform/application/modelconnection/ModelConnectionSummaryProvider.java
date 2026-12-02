package com.platform.application.modelconnection;

import com.platform.application.connections.ConnectionSummary;
import com.platform.application.connections.ConnectionSummaryProvider;
import com.platform.application.connections.ConnectionType;
import com.platform.application.connections.CredentialStatus;
import com.platform.application.connections.EnvironmentAvailability;
import com.platform.application.modelconnection.ModelConnectionDtos.ConnectionModelView;
import com.platform.application.modelconnection.ModelConnectionDtos.ConnectionView;
import com.platform.application.modelconnection.ModelConnectionDtos.LastTestView;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Language-model rows of the "Models & data" catalog. The subtitle uses the design's
 * copy: "3 models · default for agents". Per-environment chips come from credentialRef resolution
 * in each environment (legacy-key connections: the api key row's liveness). A migration-wrapped
 * Ollama connection is already stored with provider {@code OPENAI_COMPATIBLE}.
 */
@Component
public class ModelConnectionSummaryProvider implements ConnectionSummaryProvider {

    private final ModelConnectionService service;

    public ModelConnectionSummaryProvider(ModelConnectionService service) {
        this.service = service;
    }

    @Override
    public ConnectionType type() {
        return ConnectionType.LANGUAGE_MODEL;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConnectionSummary> summaries(UUID projectId) {
        return service.list(projectId).stream().map(ModelConnectionSummaryProvider::toSummary).toList();
    }

    static ConnectionSummary toSummary(ConnectionView v) {
        List<EnvironmentAvailability> envs = v.environments().stream()
                .map(e -> new EnvironmentAvailability(e.environmentId(), e.envName(), e.enabled(),
                        CredentialStatus.valueOf(e.credentialStatus()), e.problem()))
                .toList();
        LastTestView t = v.lastTest();
        ConnectionSummary.LastTest lastTest = t == null ? null : new ConnectionSummary.LastTest(t.status(), t.at(), t.failedEnvironment());
        return new ConnectionSummary(v.id(), ConnectionType.LANGUAGE_MODEL, v.provider(), v.name(), subtitle(v.models()),
                envs, lastTest, ConnectionSummary.actionFor(envs, lastTest));
    }

    /** "3 models · default for agents", "1 model · default for knowledge", "2 models · default for agents and knowledge". */
    static String subtitle(List<ConnectionModelView> models) {
        int n = models.size();
        String count = n + (n == 1 ? " model" : " models");
        boolean chat = models.stream().anyMatch(m -> ModelConnectionService.ROLE_DEFAULT_CHAT.equals(m.role()));
        boolean embedding = models.stream().anyMatch(m -> ModelConnectionService.ROLE_DEFAULT_EMBEDDING.equals(m.role()));
        if (chat && embedding) {
            return count + " · default for agents and knowledge";
        }
        if (chat) {
            return count + " · default for agents";
        }
        if (embedding) {
            return count + " · default for knowledge";
        }
        return count;
    }
}
