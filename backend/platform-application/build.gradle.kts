// Use-case services: AgentAuthorizationService, ChatExecutionService, SubagentDelegationService,
// AuditService, ApiKeyService. Orchestrates domain + persistence + langchain4j + syncintegration;
// depended on by platform-api, never the reverse.
dependencies {
    implementation(project(":platform-domain"))
    implementation(project(":platform-persistence"))
    // platform-persistence declares spring-boot-starter-data-jpa as `implementation`, so the
    // inherited Spring Data repository methods (findById/save/existsById/findAll/...) on every
    // injected *Repository here aren't visible on this module's own compile classpath without
    // redeclaring it.
    implementation(libs.spring.boot.starter.data.jpa)
    implementation(project(":platform-langchain4j"))
    implementation(project(":platform-syncintegration"))
    // platform-syncintegration defines the EnvironmentLookup/DeliveryDeduplicationPort/
    // GitWebhookSecretResolver ports and platform-github-sync the GitHubInstallationResolver port,
    // all needing a persistence-backed implementation; this module is the natural place to
    // implement them (it's the only one with both persistence and a reason to drive
    // GitWriteService/EnvironmentMergeService from the "propose change" / merge API flows), so it
    // depends on github-sync too.
    implementation(project(":platform-github-sync"))
    // GitLabProviderAdapter/GiteaProviderAdapter — the other two GitProviderPort implementations
    // GitProviderRegistry needs a bean for (see gitprovider/github/GitHubSyncBeansConfig's registry
    // bean and gitprovider/GitProviderAdapterBeansConfig, which constructs these two from
    // @Value-bound config).
    implementation(project(":platform-gitlab-sync"))
    implementation(project(":platform-gitea-sync"))
    // platform-langchain4j declares its langchain4j-* artifacts as `implementation`, so the
    // concrete LangChain4j types ChatExecutionService needs directly (ChatMemory,
    // MessageWindowChatMemory, UserMessage/AiMessage, EmbeddingModel, OpenAiEmbeddingModel — to
    // build the AssemblyRequest that module's AgentAssembler expects) aren't visible transitively;
    // redeclared here with the same BOM pin used there.
    implementation(platform(libs.langchain4j.bom.get()))
    implementation(libs.langchain4j)
    implementation(libs.langchain4j.open.ai)
    // KnowledgeIngestionService builds/writes the same PgVectorEmbeddingStore
    // KnowledgeRetrieverFactoryImpl reads from (platform-langchain4j declares this too, but as
    // `implementation` there, so not visible transitively) — the ingestion pipeline is the one
    // that owns table create/drop lifecycle, per that class's own javadoc.
    implementation(libs.langchain4j.pgvector)
    // platform-langchain4j declares opentelemetry-api as `implementation`, so it isn't visible
    // transitively — needed here directly for ToolVariablesPortImpl.saveConversationState, which
    // calls AgentInvocationSpanRegistry.activeSpanForConversation(...) (returns an OTel Span) to
    // attach a state.update span event onto whichever agent/tool invocation is currently open, per
    // the "even for handover in observability as well" requirement. Same BOM pin as that module.
    implementation(platform(libs.opentelemetry.bom.get()))
    implementation(libs.opentelemetry.api)
    // observability/ObservabilityDestinationTester: TestSpans.testSpan(...) returns the SDK's
    // SpanData (opentelemetry-sdk is `implementation` in platform-langchain4j). Same BOM pin.
    implementation(libs.opentelemetry.sdk)
    implementation(libs.spring.boot.starter)
    // Typed @ConfigurationProperties records (the `config` package) are @Validated: Spring Boot
    // only enforces their jakarta.validation constraints with a Bean Validation provider
    // (hibernate-validator) on the classpath. No entity/DTO in this codebase carries constraint
    // annotations, so this activates nothing else. Version from the Spring Boot BOM.
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.boot.starter.security)
    // Identity lives here (com.platform.application.identity): UserDetailsService, the unified
    // PlatformPrincipal (incl. an OidcUser implementation for SSO logins) and the DB-backed OAuth2
    // ClientRegistrationRepository, so spring-security-oauth2-client is needed on this module's
    // compile classpath. (The old resource-server/Jwt dependency is gone: no Bearer-JWT chain.)
    implementation(libs.spring.boot.starter.oauth2.client)
    // ChatExecutionService.streamTurn returns reactor.core.publisher.Flux<ChatEvent> (the shape
    // platform-api's SSE controller bridges to named SSE events) — not transitively present via
    // spring-boot-starter alone, so it's added explicitly here; version comes from the
    // spring-boot-dependencies BOM imported in the root build.gradle.kts.
    implementation(libs.reactor.core)
    // platform-domain/platform-persistence declare jackson-databind as `implementation` (not
    // `api`), so it isn't visible on this module's own compile classpath even though this module
    // depends on both — needed directly here for JsonNode (AuditService, AgentExecutionTrace spec
    // building, etc).
    implementation(libs.jackson.databind)
    // Same story for github-api: platform-github-sync declares it `implementation`, so this
    // module (which drives GitHubDataApiClient/GitWriteService/etc directly, per that module's
    // GitHubInstallationResolver/EnvironmentLookup ports) needs its own declaration to reference
    // org.kohsuke.github types (e.g. GHContent) returned from those calls.
    implementation(libs.github.api)
    // @Transactional (GitSyncEventHandler) — spring-boot-starter-data-jpa pulls spring-tx in
    // platform-persistence, but as an `implementation` dependency there it isn't visible here.
    implementation(libs.spring.tx)
    // KnowledgeIngestionService.fetchUrl — real HTML->readable-text extraction for URL-kind KB
    // sources (Jsoup.parse(html).text()), replacing the old raw-markup-verbatim behavior. MIT
    // licensed (verified by reading the actual LICENSE file at github.com/jhy/jsoup, not just repo
    // metadata — same bar as every other new dependency added to this codebase).
    implementation(libs.jsoup)
    // KnowledgeIngestionService.fetchContent's UPLOADED_OBJECT (real PDF) extraction —
    // PDFTextStripper. Apache License 2.0 (verified by reading the actual LICENSE file at
    // github.com/apache/pdfbox, same bar as every other new dependency added to this codebase).
    implementation(libs.pdfbox)
    // WebhookAsyncDispatcher: outbound webhook POSTs need a pluggable DNS resolver so the
    // connection goes only to the addresses WebhookUrlPolicy just vetted (DNS-rebinding/SSRF
    // guard) - java.net.http.HttpClient has no resolver hook. Version from the Spring Boot BOM;
    // already on the runtime classpath transitively (langchain4j/vector-store adapters), so this
    // adds no new artifact to the boot jar. Apache License 2.0.
    implementation(libs.httpclient5)
    // function/engine: JSONata (expressions + {{ }} templates) for Functions. Pure-Java, no I/O
    // functions, Apache License 2.0 (verified in its published POM and the source-jar headers).
    implementation(libs.jsonata)
    // function/engine: llm step output.schema meta-validation + model-output validation (JSON
    // Schema draft 2020-12). Apache License 2.0 (verified in its published POM); pulls in
    // com.ethlo.time:itu (Apache-2.0) and jackson-dataformat-yaml (already BOM-managed).
    implementation(libs.json.schema.validator)
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.security.test)
}

// docs/examples (e.g. functions/conversation-brief/function.yaml) is on the test classpath so
// ExampleFunctionsTest keeps every documented example valid.
sourceSets {
    test {
        resources {
            srcDir(rootProject.file("../docs/examples"))
        }
    }
}
