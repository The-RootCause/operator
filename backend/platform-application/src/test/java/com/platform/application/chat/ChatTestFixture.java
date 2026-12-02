package com.platform.application.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.apikey.ApiKeyService;
import com.platform.application.audit.AuditService;
import com.platform.application.authz.AgentAuthorizationService;
import com.platform.application.chat.routing.ActiveAgentService;
import com.platform.application.chat.routing.AgentRouter;
import com.platform.application.config.ChatProperties;
import com.platform.application.connections.CredentialRefResolver;
import com.platform.application.environment.StateVariableService;
import com.platform.application.function.FunctionHookService;
import com.platform.application.gitwrite.GitChangeProposalService;
import com.platform.application.handoff.HumanHandoffService;
import com.platform.application.knowledge.KnowledgeRetrievalService;
import com.platform.application.knowledge.QueryTransformService;
import com.platform.application.lifecycle.ConversationLifecycleService;
import com.platform.application.modelconnection.ModelCredentialResolver;
import com.platform.application.webhook.WebhookDeliveryService;
import com.platform.langchain4j.assembly.AgentAssembler;
import com.platform.langchain4j.assembly.EmbeddingModelFactory;
import com.platform.langchain4j.observability.AgentInvocationSpanRegistry;
import com.platform.persistence.jpa.mapper.AgentMapper;
import com.platform.persistence.jpa.mapper.KnowledgeBaseMapper;
import com.platform.persistence.jpa.mapper.ToolMapper;
import com.platform.persistence.jpa.repository.AgentExecutionTraceRepository;
import com.platform.persistence.jpa.repository.AgentKnowledgeBaseLinkRepository;
import com.platform.persistence.jpa.repository.AgentRepository;
import com.platform.persistence.jpa.repository.AgentToolGrantRepository;
import com.platform.persistence.jpa.repository.ConversationMessageRepository;
import com.platform.persistence.jpa.repository.ConversationRepository;
import com.platform.persistence.jpa.repository.ConversationStateRepository;
import com.platform.persistence.jpa.repository.EnvironmentRepository;
import com.platform.persistence.jpa.repository.KnowledgeBaseRepository;
import com.platform.persistence.jpa.repository.ModelConfigRepository;
import com.platform.persistence.jpa.repository.ModelConnectionEnvironmentRepository;
import com.platform.persistence.jpa.repository.ModelConnectionRepository;
import com.platform.persistence.jpa.repository.ProjectRepository;
import com.platform.persistence.jpa.repository.ToolRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import javax.sql.DataSource;

import static org.mockito.Mockito.mock;

/**
 * Builds the chat runtime ({@link ChatExecutionService} and its collaborators) for unit tests,
 * Spring-free: every dependency defaults to a Mockito mock and can be replaced before calling a
 * build method; optional beans ({@code activeAgentService}, {@code lifecycleService}, ...) are
 * absent while {@code null}. Each build method returns a fresh instance wired from the current
 * field values, so a test can change e.g. {@link #maxAgentHops} and rebuild.
 */
final class ChatTestFixture {

    AgentRepository agentRepository = mock(AgentRepository.class);
    AgentMapper agentMapper = mock(AgentMapper.class);
    ModelConfigRepository modelConfigRepository = mock(ModelConfigRepository.class);
    ToolRepository toolRepository = mock(ToolRepository.class);
    ToolMapper toolMapper = mock(ToolMapper.class);
    KnowledgeBaseRepository knowledgeBaseRepository = mock(KnowledgeBaseRepository.class);
    KnowledgeBaseMapper knowledgeBaseMapper = mock(KnowledgeBaseMapper.class);
    AgentKnowledgeBaseLinkRepository agentKnowledgeBaseLinkRepository = mock(AgentKnowledgeBaseLinkRepository.class);
    AgentToolGrantRepository agentToolGrantRepository = mock(AgentToolGrantRepository.class);
    AgentAuthorizationService agentAuthorizationService = mock(AgentAuthorizationService.class);
    ApiKeyService apiKeyService = mock(ApiKeyService.class);
    EmbeddingModelFactory embeddingModelFactory = mock(EmbeddingModelFactory.class);
    AgentAssembler agentAssembler = mock(AgentAssembler.class);
    ConversationRepository conversationRepository = mock(ConversationRepository.class);
    ConversationMessageRepository conversationMessageRepository = mock(ConversationMessageRepository.class);
    AgentExecutionTraceRepository agentExecutionTraceRepository = mock(AgentExecutionTraceRepository.class);
    AuditService auditService = mock(AuditService.class);
    EnvironmentRepository environmentRepository = mock(EnvironmentRepository.class);
    ProjectRepository projectRepository = mock(ProjectRepository.class);
    DataSource dataSource = mock(DataSource.class);
    ObjectMapper objectMapper = new ObjectMapper();
    WebhookDeliveryService webhookDeliveryService = mock(WebhookDeliveryService.class);
    StateVariableService stateVariableService = mock(StateVariableService.class);
    ConversationStateRepository conversationStateRepository = mock(ConversationStateRepository.class);
    ModelFallbackRetryExecutor modelFallbackRetryExecutor = mock(ModelFallbackRetryExecutor.class);
    GitChangeProposalService gitChangeProposalService = mock(GitChangeProposalService.class);
    KnowledgeRetrievalService knowledgeRetrievalService = mock(KnowledgeRetrievalService.class);

    // Optional beans: null = absent from the context.
    ActiveAgentService activeAgentService;
    ConversationLifecycleService lifecycleService;
    FunctionHookService functionHookService;
    HumanHandoffService humanHandoffService;
    QueryTransformService queryTransformService;
    AgentInvocationSpanRegistry agentInvocationSpanRegistry;

    /** {@code platform.chat.max-agent-hops}. */
    int maxAgentHops = AgentRouter.DEFAULT_MAX_HOPS;
    /** {@code platform.chat.hop-cap-fallback-message} (blank = the default). */
    String hopCapFallbackMessage = "";

    ChatExecutionService service() {
        ChatContextLookup lookup = lookup();
        TurnContextAssembler assembler = assembler();
        return new ChatExecutionService(starter(lookup), hopLoopRunner(lookup, assembler), assembler);
    }

    ChatContextLookup lookup() {
        return new ChatContextLookup(agentRepository, agentMapper, environmentRepository, projectRepository,
                provider(FunctionHookService.class, functionHookService));
    }

    ConversationStarter starter(ChatContextLookup lookup) {
        return new ConversationStarter(agentRepository, conversationRepository, agentExecutionTraceRepository,
                conversationStateRepository, stateVariableService, auditService, webhookDeliveryService,
                gitChangeProposalService, lookup, objectMapper);
    }

    TurnContextAssembler assembler() {
        ModelCredentialResolver credentials = new ModelCredentialResolver(modelConfigRepository,
                mock(ModelConnectionRepository.class), mock(ModelConnectionEnvironmentRepository.class),
                environmentRepository, mock(CredentialRefResolver.class), apiKeyService);
        return new TurnContextAssembler(agentRepository, agentMapper, modelConfigRepository, toolRepository, toolMapper,
                knowledgeBaseRepository, knowledgeBaseMapper, agentKnowledgeBaseLinkRepository, agentToolGrantRepository,
                agentAuthorizationService, embeddingModelFactory, agentAssembler, conversationMessageRepository,
                environmentRepository, dataSource, knowledgeRetrievalService, credentials, objectMapper,
                provider(QueryTransformService.class, queryTransformService));
    }

    TurnPersistence persistence() {
        return new TurnPersistence(conversationRepository, conversationMessageRepository, agentExecutionTraceRepository,
                conversationStateRepository, auditService, webhookDeliveryService, objectMapper,
                provider(ConversationLifecycleService.class, lifecycleService));
    }

    HopLoopRunner hopLoopRunner() {
        return hopLoopRunner(lookup(), assembler());
    }

    private HopLoopRunner hopLoopRunner(ChatContextLookup lookup, TurnContextAssembler assembler) {
        return new HopLoopRunner(conversationRepository, lookup, assembler, persistence(), modelFallbackRetryExecutor,
                webhookDeliveryService, objectMapper,
                provider(ActiveAgentService.class, activeAgentService),
                provider(HumanHandoffService.class, humanHandoffService),
                provider(AgentInvocationSpanRegistry.class, agentInvocationSpanRegistry),
                new ChatProperties(maxAgentHops, hopCapFallbackMessage));
    }

    /** An {@link ObjectProvider} serving {@code bean}, or an empty one when {@code bean} is null. */
    static <T> ObjectProvider<T> provider(Class<T> type, T bean) {
        StaticListableBeanFactory factory = new StaticListableBeanFactory();
        if (bean != null) {
            factory.addBean(type.getName(), bean);
        }
        return factory.getBeanProvider(type);
    }
}
