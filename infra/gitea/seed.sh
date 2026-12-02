#!/bin/sh
# Idempotent seeding for the local `gitea` service — run as the `gitea-init` container's command,
# sharing the `gitea` service's own /data volume (so `gitea admin user create` operates directly on
# the same sqlite DB the running `gitea` server writes to — the standard "CLI in a sidecar
# container over a shared volume" idiom for auto-provisioning a Gitea admin in Docker Compose,
# since there's no HTTP API to create the very first admin user).
#
# Safe to run on every `docker compose up`: every step checks "does this already exist" before
# acting, so re-running never fails on "already exists".
#
# Runs on gitea/gitea's own image (Alpine-based - see this dir's own CLAUDE.md notes for what's
# actually installed): /bin/sh is present, curl is present, jq is NOT present, so JSON bodies
# below are built with printf and responses are grepped/matched with plain shell + sed rather than
# parsed properly - fine for the fixed, known shapes seeded here.
set -eu

: "${GITEA_ADMIN_USERNAME:?GITEA_ADMIN_USERNAME must be set}"
: "${GITEA_ADMIN_PASSWORD:?GITEA_ADMIN_PASSWORD must be set}"
GITEA_ADMIN_EMAIL="${GITEA_ADMIN_EMAIL:-${GITEA_ADMIN_USERNAME}@example.local}"
SEED_REPO_NAME="${GITEA_SEED_REPO_NAME:-test-repo}"
# Container-to-container base URL - this script runs in a sibling container on the same `platform`
# network, so it reaches the `gitea` service by its Compose service name, not localhost.
API="http://gitea:3000/api/v1"

echo "[gitea-init] waiting for gitea's app.ini to exist (first boot creates it)..."
until [ -f /data/gitea/conf/app.ini ]; do
  sleep 1
done

echo "[gitea-init] ensuring admin user '${GITEA_ADMIN_USERNAME}' exists..."
if gitea admin user list | awk '{print $2}' | grep -qx "${GITEA_ADMIN_USERNAME}"; then
  echo "[gitea-init] user '${GITEA_ADMIN_USERNAME}' already exists, skipping create."
else
  # Tolerate a concurrent/previous create racing us (exit 1 with "already exists" in stderr) -
  # the awk/grep check above is the primary guard, this is a belt-and-suspenders fallback.
  create_output=$(gitea admin user create \
    --username "${GITEA_ADMIN_USERNAME}" \
    --password "${GITEA_ADMIN_PASSWORD}" \
    --email "${GITEA_ADMIN_EMAIL}" \
    --admin \
    --must-change-password=false 2>&1) && rc=0 || rc=$?
  echo "${create_output}"
  if [ "${rc}" -ne 0 ] && ! echo "${create_output}" | grep -qi "already exists"; then
    echo "[gitea-init] FATAL: user creation failed" >&2
    exit 1
  fi
fi

echo "[gitea-init] waiting for gitea's HTTP API to answer..."
until curl -sf -o /dev/null "http://gitea:3000/api/healthz"; do
  sleep 1
done

repo_status=$(curl -s -o /dev/null -w '%{http_code}' \
  -u "${GITEA_ADMIN_USERNAME}:${GITEA_ADMIN_PASSWORD}" \
  "${API}/repos/${GITEA_ADMIN_USERNAME}/${SEED_REPO_NAME}")

if [ "${repo_status}" = "200" ]; then
  echo "[gitea-init] repo '${GITEA_ADMIN_USERNAME}/${SEED_REPO_NAME}' already exists, skipping create."
else
  echo "[gitea-init] creating repo '${GITEA_ADMIN_USERNAME}/${SEED_REPO_NAME}'..."
  curl -sf -u "${GITEA_ADMIN_USERNAME}:${GITEA_ADMIN_PASSWORD}" \
    -H "Content-Type: application/json" \
    -d "$(printf '{"name":"%s","auto_init":true,"default_branch":"main","description":"Seeded local test repo for the platform-gitea-sync write-path integration test (agents/tools placeholder structure)."}' "${SEED_REPO_NAME}")" \
    "${API}/user/repos" > /dev/null
fi

# Seed a bit of realistic structure (agents/, tools/ placeholders) alongside the auto_init README,
# so GitChangeProposalService-driven writes have somewhere real to land. Each file is created only
# if it doesn't already exist (idempotent re-run).
seed_file() {
  filepath="$1"
  content="$2"
  message="$3"
  status=$(curl -s -o /dev/null -w '%{http_code}' \
    -u "${GITEA_ADMIN_USERNAME}:${GITEA_ADMIN_PASSWORD}" \
    "${API}/repos/${GITEA_ADMIN_USERNAME}/${SEED_REPO_NAME}/contents/${filepath}?ref=main")
  if [ "${status}" = "200" ]; then
    echo "[gitea-init] ${filepath} already exists, skipping."
    return 0
  fi
  content_b64=$(printf '%s' "${content}" | base64 | tr -d '\n')
  curl -sf -u "${GITEA_ADMIN_USERNAME}:${GITEA_ADMIN_PASSWORD}" \
    -H "Content-Type: application/json" \
    -d "$(printf '{"content":"%s","message":"%s","branch":"main"}' "${content_b64}" "${message}")" \
    "${API}/repos/${GITEA_ADMIN_USERNAME}/${SEED_REPO_NAME}/contents/${filepath}" > /dev/null
  echo "[gitea-init] seeded ${filepath}."
}

seed_file "agents/.gitkeep" "" "seed: add agents/ placeholder"
seed_file "tools/.gitkeep" "" "seed: add tools/ placeholder"

echo "[gitea-init] seeding complete."
