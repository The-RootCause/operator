# CLAUDE.md — platform-bootstrap

The actual runnable Spring Boot application: wires every other module together via component
scanning, holds `application.yml`/`application-local.yml`, and the `Application` main class. See
[backend/CLAUDE.md](../CLAUDE.md)'s module graph — this is the leaf every other module feeds into,
and its own "Local dev without Docker rebuilds" section for the `dev-run.sh`/devtools workflow this
module is built to support.

## Dependency rules

The only module allowed to depend on every other one (`platform-domain`, `platform-persistence`,
`platform-syncintegration`, `platform-application`, `platform-langchain4j`, `platform-github-sync`,
`platform-api`). Nothing depends on `platform-bootstrap` — it has no consumers, only dependencies.

## Conventions specific to this module

- `Application.java` declares `@SpringBootApplication(scanBasePackages = "com.platform")`
  explicitly, rather than relying on the annotated class's own package as the implicit scan root —
  necessary because the modules it wires together live under sibling packages
  (`com.platform.domain`, `com.platform.persistence`, `com.platform.application`,
  `com.platform.langchain4j`, `com.platform.api`, `com.platform.githubsync`, `com.platform.sync`),
  not a single subtree under `com.platform.bootstrap`. If you add a new module with a package
  outside `com.platform.*`, it won't get component-scanned without changing this.
- **Only `application.yml` and `application-local.yml` exist** in
  `src/main/resources` (there is no `application-docker.yml`); the
  default profile in `application.yml` already targets the Docker-network hostnames, and
  `application-local.yml` is the one override profile, activated for host-JVM dev runs (see
  `dev-run.sh` in the root `backend/CLAUDE.md`).
- `tasks.named<Jar>("jar") { enabled = false }` disables the plain (non-executable) jar the Spring
  Boot Gradle plugin produces by default alongside the real `bootJar` — this module's `Dockerfile`
  build stage globs `build/libs/*.jar` expecting exactly one file; leaving both jars present breaks
  that glob (see the comment above that block).
- `spring-boot-devtools` is `developmentOnly` here, never in the shipped `bootJar` — it's what
  makes `dev-run.sh`'s edit/recompile loop auto-restart the app without a manual process restart.
