// The provider-neutral git-sync layer: the seam ports between the backend and the git providers
// (EnvironmentSyncListener, ConfigFileParser, ConflictNotificationPort, GitProviderPort + their
// DTOs) AND the provider-neutral engine pieces every adapter shares — definition parsing
// (com.platform.sync.parsing), YAML serialization (sync.serialize), the semantic diff (sync.diff),
// the provider-agnostic write path (sync.write) and the push-webhook path for Gitea/GitLab plus the
// BranchSyncCoordinator every provider's push feeds (sync.webhook). Both platform-application
// (consumer) and the platform-*-sync adapter modules depend on this, never on each other. Still
// never depends on platform-persistence: anything Postgres-backed is a port implemented in
// platform-application.
dependencies {
    implementation(project(":platform-domain"))
    // YamlConfigFileParser / SkillMarkdown / YamlEntitySerializer.
    implementation(libs.snakeyaml)
    // ProviderPushPayloads + GitProviderWebhookController read webhook bodies as JsonNode.
    implementation(libs.jackson.databind)
    implementation(libs.slf4j.api)
    // GitProviderWebhookController's @RestController/@PostMapping/ResponseEntity only — plain
    // spring-web (same as platform-gitea-sync/platform-gitlab-sync), not the Boot web starter; the
    // controller is picked up by platform-bootstrap's component scan of com.platform.
    implementation(libs.spring.web)
    testImplementation(libs.spring.boot.starter.test)
}
