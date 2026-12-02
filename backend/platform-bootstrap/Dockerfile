# Multi-stage build for the runnable Spring Boot app (the platform-bootstrap module wires every
# other backend module together — see platform-bootstrap/build.gradle.kts).
#
# Build context is expected to be the whole `backend/` directory (a multi-module Gradle build
# needs settings.gradle.kts plus every sibling module), with this Dockerfile referenced
# explicitly, e.g. from infra/docker-compose.yml:
#   build:
#     context: ../backend
#     dockerfile: platform-bootstrap/Dockerfile
#
FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace

# 1) Gradle wrapper distribution in its OWN layer, keyed only on the wrapper files. It used to be
#    downloaded inside the `COPY . .` layer below, so every source edit re-downloaded ~130 MB, and a
#    stalled download hung the whole build with no timeout. Each attempt now has a hard deadline
#    (WRAPPER_ATTEMPT_SECONDS) and the download is retried WRAPPER_ATTEMPTS times with a growing
#    pause; a partial download is wiped between attempts so the next one starts clean.
ARG WRAPPER_ATTEMPTS=4
ARG WRAPPER_ATTEMPT_SECONDS=240
COPY gradlew ./
COPY gradle/wrapper ./gradle/wrapper
RUN chmod +x ./gradlew && \
    attempt=1; \
    until timeout --kill-after=10 "${WRAPPER_ATTEMPT_SECONDS}" ./gradlew --version --no-daemon --quiet; do \
        if [ "${attempt}" -ge "${WRAPPER_ATTEMPTS}" ]; then \
            echo "Gradle wrapper download failed after ${attempt} attempt(s)" >&2; exit 1; \
        fi; \
        echo "Gradle wrapper download attempt ${attempt} failed or timed out; retrying" >&2; \
        rm -rf /root/.gradle/wrapper/dists/*/*/*.part /root/.gradle/wrapper/dists/*/*/*.lck; \
        sleep $((attempt * 5)); \
        attempt=$((attempt + 1)); \
    done

# 2) The multi-module project itself. (No .dockerignore has been added here to keep this
#    Dockerfile the only infra-layer change inside backend/ - consider adding one to exclude
#    .gradle/ and */build/ from the build context as a follow-up, for faster/smaller builds.)
COPY . .

# 3) Build with a BuildKit cache mount for the dependency jars (/root/.gradle/caches): rebuilding
#    after a source change reuses the resolved Maven artifacts instead of downloading them again.
#    The mount is not part of the image, so the bootJar is copied out to /workspace/app.jar inside
#    the same RUN. Requires BuildKit (the default builder in current Docker / docker compose).
RUN --mount=type=cache,id=platform-backend-gradle-caches,target=/root/.gradle/caches \
    chmod +x ./gradlew && \
    ./gradlew :platform-bootstrap:bootJar --no-daemon -x test && \
    # bootJar is the only executable jar this module produces (the plain, non-boot jar task is
    # disabled by the Spring Boot Gradle plugin by default); normalize its name so the runtime
    # stage below can COPY a single, predictable filename regardless of module version.
    cp platform-bootstrap/build/libs/*.jar /workspace/app.jar

FROM eclipse-temurin:21-jre AS runtime
WORKDIR /app

# curl is used by the compose-level healthcheck against Spring Actuator; the JRE base image
# doesn't ship it.
RUN apt-get update && \
    apt-get install -y --no-install-recommends curl && \
    rm -rf /var/lib/apt/lists/*

COPY --from=build /workspace/app.jar /app/app.jar

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
