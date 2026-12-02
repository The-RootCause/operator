// Gitea REST API v1 implementation of platform-syncintegration's GitProviderPort, via a plain
// Spring RestClient (no Gitea SDK library). Depends only on platform-domain +
// platform-syncintegration (never platform-persistence directly) so it can be built/tested
// standalone, mirroring platform-github-sync's / platform-gitlab-sync's module boundary. Exists
// purely as a local/self-hosted test target — see infra/docker-compose.yml's seeded `gitea`
// service and this module's own CLAUDE.md — so the full write path (branch, commit, PR) is
// exercisable end to end without a real GitHub/GitLab account or network access.
dependencies {
    implementation(project(":platform-domain"))
    implementation(project(":platform-syncintegration"))
    implementation(libs.spring.web)
    implementation(libs.jackson.databind)
    testImplementation(libs.spring.boot.starter.test)
}
