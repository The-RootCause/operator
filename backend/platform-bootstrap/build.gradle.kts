// The actual runnable Spring Boot application module: wires every other module together via
// component scanning, holds application.yml / application-local.yml, and the main class.
plugins {
    alias(libs.plugins.spring.boot)
}

// The Spring Boot Gradle plugin's modern default produces BOTH an executable bootJar and a
// "-plain" library jar side by side (older versions disabled the plain one by default, which is
// what platform-bootstrap/Dockerfile's build stage assumed when it globs `build/libs/*.jar`
// expecting exactly one file; a plain host `./gradlew build` would otherwise produce both and
// break that glob). Nothing outside this module's own bootJar ever consumes the plain jar as
// a library dependency, so disable it to restore the single-jar invariant the Dockerfile expects.
tasks.named<Jar>("jar") {
    enabled = false
}

dependencies {
    implementation(project(":platform-domain"))
    implementation(project(":platform-persistence"))
    implementation(project(":platform-syncintegration"))
    implementation(project(":platform-application"))
    implementation(project(":platform-langchain4j"))
    implementation(project(":platform-github-sync"))
    implementation(project(":platform-api"))
    implementation(libs.spring.boot.starter.actuator)
    // ./gradlew :platform-bootstrap:bootRun for local dev (see ../CLAUDE.md "Local dev without
    // Docker rebuilds") — devtools gives it auto-restart on recompile so editing Java and hitting
    // build/rebuild is enough, no manual process restart. developmentOnly means this never ships
    // in the bootJar (excluded from the runtime classpath at packaging time).
    developmentOnly(libs.spring.boot.devtools)
    testImplementation(libs.spring.boot.starter.test)
    // AuthAndOrgAccessIT: full-context @SpringBootTest against a real Postgres (Testcontainers,
    // same pgvector image as infra/docker-compose.yml) — login, lockout, sessions, org authz, SSO.
    testImplementation(libs.spring.boot.starter.security)
    testImplementation(libs.spring.boot.starter.oauth2.client)
    testImplementation(libs.spring.boot.starter.web)
    testImplementation(libs.spring.security.test)
    testImplementation(libs.spring.boot.testcontainers)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.junit.jupiter)
    // VectorDatabaseAndRerankerIT stubs EmbeddingModelFactory with a LangChain4j EmbeddingModel.
    testImplementation(platform(libs.langchain4j.bom.get()))
    testImplementation(libs.langchain4j.core)
    // ModelConnectionsIT seeds rows with JdbcTemplate and reads Spring Data repositories (already on
    // the runtime classpath through platform-persistence; this only exposes the types to test code).
    testImplementation(libs.spring.boot.starter.data.jpa)
    // RuntimeV4IT builds a real PDF attachment (same PDFBox version platform-application uses).
    testImplementation(libs.pdfbox)
    // RuntimeSocketIT: a real Socket.IO v4 (EIO=4) Java client against /v4/interact/socket. MIT.
    testImplementation(libs.socketio.client)
    // OtlpTraceExportIT: decodes the OTLP ExportTraceServiceRequest its in-process receiver gets, and
    // force-flushes the SDK bean.
    testImplementation(libs.opentelemetry.proto)
    testImplementation(platform(libs.opentelemetry.bom.get()))
    testImplementation(libs.opentelemetry.sdk)
}

tasks.withType<Test> {
    // Each distinct @SpringBootTest context stays cached for the whole run (plus its Testcontainers
    // clients); the 512m default test heap runs out once there are ~18 ITs.
    maxHeapSize = "1536m"
    // AesGcmCipher reads this straight from the process environment (SSO client secrets in the IT).
    environment("API_KEY_ENCRYPTION_SECRET", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=")
    // Every cached @SpringBootTest context starts the V4 Socket.IO server; an ephemeral port keeps
    // them from colliding on the fixed default (RuntimeSocketIT sets its own known port).
    systemProperty("platform.runtime.socket.port", "0")
    // ITs must never reach a git host: no startup push-webhook registration pass.
    systemProperty("platform.git-webhooks.register-on-startup", "false")
}
