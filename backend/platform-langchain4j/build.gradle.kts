// LangChain4j integration layer: AgentAssembler, ChatModelFactory, ToolSpecFactory,
// KnowledgeRetrieverFactory, DelegatingSubagentTool. Depends only on platform-domain so it stays
// swappable/testable behind platform-application's AgentExecutionPort.
dependencies {
    implementation(project(":platform-domain"))
    implementation(platform(libs.langchain4j.bom.get()))
    implementation(libs.langchain4j)
    implementation(libs.langchain4j.open.ai)
    implementation(libs.langchain4j.anthropic)
    implementation(libs.langchain4j.pgvector)
    implementation(libs.langchain4j.mcp)
    // Agent skills (runtime.skills, docs/skills.md): activate_skill / read_skill_resource tools and the
    // available-skills catalog. 1.20.0-beta30 via the BOM's langchain4j.beta.version; its only
    // LangChain4j dependency is langchain4j 1.20.0 (verified against the published POM), plus
    // commonmark for its own file-system loader, which this platform doesn't use.
    implementation(libs.langchain4j.skills)
    // Pluggable vector stores + re-rankers (com.platform.langchain4j.integration). Only the
    // providers shipped as GA in IntegrationCatalog are on the classpath; every other catalog entry
    // is COMING_SOON precisely so its (sometimes heavy) client isn't pulled in. All four resolve to
    // 1.20.0-beta30 via the BOM's langchain4j.beta.version, verified against the published BOM POM.
    // qdrant brings io.qdrant:client + grpc (the heaviest); cohere/jina/voyage-ai
    // are thin HTTP clients on langchain4j's own http-client.
    // Align the gRPC artifacts io.qdrant:client pulls in (mixed 1.75/1.77 otherwise).
    implementation(platform(libs.grpc.bom.get()))
    implementation(libs.langchain4j.qdrant)
    implementation(libs.langchain4j.cohere)
    implementation(libs.langchain4j.jina)
    implementation(libs.langchain4j.voyage.ai)
    // Every other vector store / scoring module in the 1.20.0 BOM, each behind one small adapter
    // (com.platform.langchain4j.integration.adapters). Sizes of the heavy ones are documented in
    // backend/CLAUDE.md "Models & data connections".
    implementation(libs.langchain4j.pinecone)
    implementation(libs.langchain4j.weaviate)
    implementation(libs.langchain4j.milvus)
    implementation(libs.langchain4j.chroma)
    implementation(libs.langchain4j.elasticsearch)
    implementation(libs.langchain4j.opensearch)
    implementation(libs.langchain4j.mongodb.atlas)
    implementation(libs.langchain4j.azure.ai.search)
    implementation(libs.langchain4j.azure.cosmos.mongo.vcore)
    implementation(libs.langchain4j.azure.cosmos.nosql)
    implementation(libs.langchain4j.cassandra)
    implementation(libs.langchain4j.couchbase)
    implementation(libs.langchain4j.infinispan)
    implementation(libs.langchain4j.mariadb)
    implementation(libs.langchain4j.oracle)
    implementation(libs.langchain4j.vespa)
    implementation(libs.langchain4j.coherence)
    implementation(libs.langchain4j.tablestore)
    implementation(libs.langchain4j.vertex.ai)
    implementation(libs.langchain4j.watsonx)
    implementation(libs.langchain4j.onnx.scoring)
    // AZURE_OPENAI no longer uses a separate SDK — ChatModelFactoryImpl folds it into the shared
    // langchain4j-open-ai builder path (real Azure endpoint/api-key support confirmed feasible via
    // OpenAiChatModelBuilder#customHeaders/#customQueryParams — see that class's javadoc), so
    // langchain4j-azure-open-ai has been removed entirely.
    //
    // BEDROCK is genuinely separate (AWS SigV4/IAM, not a bearer-token REST API). Verified against
    // the real maven-metadata.xml (not the stale search.maven.org index, which reported a
    // misleading 1.0.0-beta5 "latest"): this module's actual latest/release is 1.20.0, the same
    // line as langchain4j-core/-open-ai/-anthropic above — no BOM-line mismatch risk.
    implementation(libs.langchain4j.bedrock)
    // Bedrock CONTROL-plane client (ListFoundationModels) for language-model connection discovery
    // (discovery/ModelDiscoveryClientImpl). Pinned to the exact AWS SDK version langchain4j-bedrock
    // already resolves for bedrockruntime, so the shared awssdk core jars stay one coherent set.
    implementation(libs.aws.sdk.bedrock)
    // Extra language-model providers (language-model connections catalog; ChatModelFactoryImpl /
    // EmbeddingModelFactoryImpl). All from the 1.20.0 BOM: mistral-ai and google-ai-gemini resolve to
    // the stable line, vertex-ai(-gemini), hugging-face and watsonx to 1.20.0-beta30. Jar-size impact
    // is documented in backend/CLAUDE.md "Language-model connections". Ollama needs no module (it
    // keeps using Ollama's OpenAI-compatible /v1 endpoint through langchain4j-open-ai), and neither
    // do the Groq / DeepSeek / Together / OpenRouter / Fireworks / GitHub Models presets.
    implementation(libs.langchain4j.mistral.ai)
    implementation(libs.langchain4j.google.ai.gemini)
    implementation(libs.langchain4j.vertex.ai.gemini)
    implementation(libs.langchain4j.vertex.ai)
    implementation(libs.langchain4j.hugging.face)
    implementation(libs.langchain4j.watsonx)
    implementation(libs.spring.context)
    // @ConfigurationProperties binding for observability/export/ObservabilityProperties
    // (platform.observability.exporters[n] list, relaxed env-var binding).
    implementation(libs.spring.boot)
    // JsSandboxToolExecutor (assembly/, the JAVASCRIPT tool kind) — see gradle/libs.versions.toml's
    // graalvmPolyglot version comment for the version-verification rationale. js-community is a
    // dependency-umbrella POM (no jar of its own) that pulls in the actual GraalJS engine
    // implementation jars needed for Context.newBuilder("js") to find a JS language installed.
    implementation(libs.graalvm.polyglot)
    implementation(libs.graalvm.js.community)
    // com.platform.langchain4j.observability: hand-rolled OpenInference OpenTelemetry tracing
    // exported over OTLP (http/protobuf or gRPC) to any number of destinations. opentelemetry-sdk +
    // -exporter-otlp are needed here (not just -api) because OpenTelemetryConfig builds the real
    // SDK/exporters itself, rather than deferring to a Spring Boot OTel starter.
    implementation(platform(libs.opentelemetry.bom.get()))
    implementation(libs.opentelemetry.api)
    implementation(libs.opentelemetry.sdk)
    implementation(libs.opentelemetry.exporter.otlp)
    // TestSpans encodes an ExportTraceServiceRequest itself (TraceRequestMarshaler) so the "Send
    // test span" call can report the real HTTP status through the SSRF-pinned client.
    implementation(libs.opentelemetry.exporter.otlp.common)
    // JsonNodes (existing) already relies on jackson-databind being resolvable here; declared
    // explicitly (rather than relying on it leaking transitively from platform-domain's own
    // `implementation` dependency) now that TracingChatModelListener/AgentInvocationStartedListener
    // use ObjectMapper directly too.
    implementation(libs.jackson.databind)
    // Logger in TracingChatModelListener — version comes from the spring-boot-dependencies BOM
    // every subproject already imports (root build.gradle.kts), so no explicit version needed.
    implementation(libs.slf4j.api)
    testImplementation(libs.spring.boot.starter.test)
    // Decodes OTLP requests in the in-process receiver tests (OtlpExportPipelineTest).
    testImplementation(libs.opentelemetry.proto)
    // EmbeddingStoreFactoryIT: real Qdrant + Chroma (+ pgvector) containers. Version from the
    // Spring Boot BOM (same Testcontainers line platform-persistence/-bootstrap already use).
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.testcontainers.postgresql)
}
