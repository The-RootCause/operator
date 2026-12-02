// The GitHub adapter: GitHub App auth, GitHubProviderAdapter, repo provisioning, the GitHub webhook
// endpoint + handlers, and the GitHub-only atomic environment merge. The provider-neutral
// parse/serialize/diff/write/webhook engine lives in platform-syncintegration. Implements
// platform-syncintegration's ports; depends only on platform-syncintegration + platform-domain
// (never platform-persistence directly) so it can be built/tested standalone.
dependencies {
    implementation(project(":platform-domain"))
    implementation(project(":platform-syncintegration"))
    implementation(libs.spring.boot.starter.web)
    implementation(libs.github.api)
    implementation(libs.java.jwt)
    // github-api's org.kohsuke.github.extras.authorization.JWTTokenProvider (real GitHub App JWT
    // signing, used by GitHubAppAuthenticator) needs the JJWT suite at runtime, but github-api's
    // own POM marks all three jjwt-* artifacts <optional>true</optional> (version 0.12.6, per that
    // POM's jjwt.suite.version property) -- Gradle correctly does NOT pull optional dependencies
    // transitively, so without these explicit lines this class loads fine at compile time
    // (jjwt-api's interfaces resolve) but throws NoClassDefFoundError: io/jsonwebtoken/Jwts the
    // first time a real GitHub App JWT is actually signed (jjwt-impl/jjwt-jackson genuinely
    // missing from the runtime classpath). This code path was never previously exercised with a
    // real App ID + private key in this project (see this module's CLAUDE.md's documented gap:
    // the one seeded dev project had empty githubRepoOwner/githubRepoName), so the gap was latent
    // until a real installation was actually wired up and hit for the first time.
    implementation(libs.jjwt.api)
    runtimeOnly(libs.jjwt.impl)
    runtimeOnly(libs.jjwt.jackson)
    testImplementation(libs.spring.boot.starter.test)
}
