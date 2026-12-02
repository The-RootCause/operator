#!/usr/bin/env bash
# Runs platform-bootstrap directly on the host JVM (via ./gradlew bootRun) against the rest of the
# stack still running in Docker Compose (postgres, gitea) — see ../CLAUDE.md "Local dev without Docker rebuilds". Much faster than rebuilding the
# backend's Docker image for every code change: this is a normal incremental Gradle build + JVM
# start, and with spring-boot-devtools on the classpath, editing a Java file and recompiling (from
# your IDE, or `./gradlew :platform-bootstrap:classes`) auto-restarts the running app.
#
# Prerequisite: `docker compose up -d postgres gitea gitea-init` from infra/ (everything except
# `backend`/`frontend-next` — this script IS your
# backend; `docker compose stop backend` first if the containerized backend is already up, since
# both would otherwise fight over port 28080). No gateway/routing trick needed — this just binds to
# localhost:28080, the exact same host port the containerized backend is published on.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BACKEND_DIR="$(dirname "$SCRIPT_DIR")"
ENV_FILE="$BACKEND_DIR/../infra/.env"

if [[ ! -f "$ENV_FILE" ]]; then
  echo "error: $ENV_FILE not found — run infra/scripts/generate-env.sh first (see SETUP.md)." >&2
  exit 1
fi

set -a
# shellcheck disable=SC1090
source "$ENV_FILE"
set +a

# infra/.env's POSTGRES_PASSWORD is what Postgres actually enforces (docker-compose.yml's
# `postgres` service); application.yml's SPRING_DATASOURCE_PASSWORD default ("platform") is just a
# placeholder for when infra/.env hasn't been customized yet, and won't match a real password.
export SPRING_DATASOURCE_PASSWORD="$POSTGRES_PASSWORD"
export SPRING_PROFILES_ACTIVE="local${SPRING_PROFILES_ACTIVE:+,$SPRING_PROFILES_ACTIVE}"

cd "$BACKEND_DIR"
exec ./gradlew :platform-bootstrap:bootRun
