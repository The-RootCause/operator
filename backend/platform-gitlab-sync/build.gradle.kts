// GitLab REST API v4 implementation of platform-syncintegration's GitProviderPort, via a plain
// Spring RestClient (no GitLab SDK library). Depends only on platform-domain +
// platform-syncintegration (never platform-persistence directly) so it can be built/tested
// standalone, mirroring platform-github-sync's module boundary.
dependencies {
    implementation(project(":platform-domain"))
    implementation(project(":platform-syncintegration"))
    implementation(libs.spring.web)
    implementation(libs.jackson.databind)
    testImplementation(libs.spring.boot.starter.test)
}
