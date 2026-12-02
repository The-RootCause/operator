package com.platform.application.modelconnection;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.apikey.ApiKeyService;
import com.platform.application.audit.AuditService;
import com.platform.application.connections.ConnectionsCatalog;
import com.platform.application.connections.CredentialRefResolver;
import com.platform.application.connections.TestRunRegistry;
import com.platform.application.modelconfig.ModelCapabilityService;
import com.platform.application.modelconfig.ModelConfigRefs;
import com.platform.langchain4j.discovery.ModelDiscoveryClient;
import com.platform.persistence.jpa.repository.ApiKeyRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ModelConnectionEnvironmentRepository;
import com.platform.persistence.jpa.repository.ModelConnectionRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import org.springframework.beans.factory.ObjectProvider;

import static org.mockito.Mockito.mock;

/**
 * The model-connection beans wired by hand over mocked repositories, the way Spring wires them.
 * {@link ModelConfigRefs} is absent (as in the old setter-injected unit tests), so new rows get no slug.
 */
final class ModelConnectionFixture {

    final ModelConnectionRepository connectionRepository;
    final ModelConfigRepository modelConfigRepository;
    final ProjectRepository projectRepository;
    final ModelConnectionEnvironmentRepository connectionEnvironmentRepository = mock(ModelConnectionEnvironmentRepository.class);
    final CredentialRefResolver credentialRefResolver = mock(CredentialRefResolver.class);
    final TestRunRegistry testRunRegistry = new TestRunRegistry();
    final ModelCapabilityService capabilities = new ModelCapabilityService();
    final ConnectionsCatalog catalog = new ConnectionsCatalog();
    final ObjectMapper objectMapper = new ObjectMapper();

    final ModelConnectionValidator validator;
    final ModelConnectionDiscovery discovery;
    final ModelConnectionRoles roles;
    final ModelConnectionViews views;
    final ModelConnectionMaterializer materializer;
    final ModelConnectionService service;

    ModelConnectionFixture() {
        this(mock(ModelConnectionRepository.class), mock(ModelConfigRepository.class), mock(ProjectRepository.class));
    }

    @SuppressWarnings("unchecked")
    ModelConnectionFixture(ModelConnectionRepository connectionRepository, ModelConfigRepository modelConfigRepository,
                           ProjectRepository projectRepository) {
        this.connectionRepository = connectionRepository;
        this.modelConfigRepository = modelConfigRepository;
        this.projectRepository = projectRepository;
        validator = new ModelConnectionValidator(modelConfigRepository, testRunRegistry, catalog, capabilities);
        discovery = new ModelConnectionDiscovery(connectionRepository, modelConfigRepository, mock(ApiKeyService.class),
                credentialRefResolver, catalog, capabilities, mock(ModelDiscoveryClient.class), validator);
        roles = new ModelConnectionRoles(connectionRepository, modelConfigRepository);
        views = new ModelConnectionViews(connectionEnvironmentRepository, modelConfigRepository, mock(ApiKeyRepository.class),
                credentialRefResolver, capabilities);
        materializer = new ModelConnectionMaterializer(connectionRepository, connectionEnvironmentRepository,
                modelConfigRepository, credentialRefResolver, validator, roles, mock(ObjectProvider.class), objectMapper);
        service = new ModelConnectionService(connectionRepository, connectionEnvironmentRepository, modelConfigRepository,
                projectRepository, validator, discovery, materializer, roles, views, mock(AuditService.class), objectMapper);
    }
}
