// REST controllers, SSE streaming endpoint, Spring Security config (session/form login, per-org
// OIDC SSO via oauth2Login, method security, org-scoped authorization).
// Depends only on platform-application (never persistence/langchain4j directly) so controllers
// stay thin and framework-integration concerns stay in one place.
dependencies {
    implementation(project(":platform-domain"))
    implementation(project(":platform-application"))
    implementation(libs.spring.boot.starter.web)
    implementation(libs.spring.boot.starter.webflux) // WebClient for SSE emitters + reactive bits
    implementation(libs.spring.boot.starter.oauth2.client)
    implementation(libs.spring.boot.starter.security)
    // jakarta.validation constraints on RuntimeSocketProperties (@Validated @ConfigurationProperties).
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.session.jdbc)
    // Exposes GET /v3/api-docs (raw OpenAPI 3 JSON, auto-derived from the real @RestController
    // classes/DTOs in this module) + a Swagger UI at /swagger-ui.html. Added so frontend-next can
    // generate real, backend-verified TS types/client code from the actual API surface instead of
    // hand-maintaining a mirrored types file (see frontend-next/CLAUDE.md). 2.8.6 verified against
    // Maven Central (search.maven.org) as the latest 2.8.x release, which targets Spring Boot
    // 3.4.x (this project pins spring-boot 3.4.1, see gradle/libs.versions.toml).
    implementation(libs.springdoc.openapi.starter.webmvc.ui)
    // Voiceflow V4 Socket.IO runtime (/v4/interact/socket, RuntimeSocketServer): its own Netty port.
    // Apache-2.0 (license block of the published POM); 2.0.14 is the latest release on Maven Central
    // (repo1 maven-metadata.xml, 2026-11-26) and serves Socket.IO v4 clients (Engine.IO protocol 4)
    // as well as older EIO=3 ones. Netty itself is version-managed by the Spring Boot BOM.
    implementation(libs.netty.socketio)
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.security.test)
}
