// JPA entities + Spring Data repositories + Flyway migrations. Materialized, queryable index of
// git-tracked entities (agents/tools/functions/skills/knowledge_bases) plus purely-Postgres runtime and
// identity state (conversations, audit_log, api_keys, sync_conflicts, webhook inbox).
dependencies {
    implementation(project(":platform-domain"))
    implementation(libs.spring.boot.starter.data.jpa)
    implementation(libs.flyway.core)
    implementation(libs.flyway.database.postgresql)
    runtimeOnly(libs.postgresql)
    // Not transitively pulled in by spring-boot-starter-data-jpa; needed both to reference
    // com.fasterxml.jackson.databind.JsonNode from entity fields and, at runtime, for
    // Hibernate 6's built-in @JdbcTypeCode(SqlTypes.JSON) support to have a JSON mapper to use.
    implementation(libs.jackson.databind)
    implementation(libs.mapstruct)
    annotationProcessor(libs.mapstruct.processor)
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.testcontainers.postgresql.pinned)
    testImplementation(libs.testcontainers.junit.jupiter.pinned)
}
