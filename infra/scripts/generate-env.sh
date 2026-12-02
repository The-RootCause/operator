#!/usr/bin/env bash
# Creates infra/.env from infra/.env.example and fills every generated secret with a fresh random
# value (openssl rand). External credentials you get from a third party (the optional GitHub App id,
# webhook secret and template repo) keep their placeholders; edit them by hand if you use GitHub.
#
# Usage:
#   infra/scripts/generate-env.sh           # refuses to touch an existing infra/.env
#   infra/scripts/generate-env.sh --force   # overwrites it (new secrets; wipe volumes afterwards:
#                                           #   cd infra && docker compose down -v)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
INFRA_DIR="$(dirname "$SCRIPT_DIR")"
EXAMPLE="$INFRA_DIR/.env.example"
TARGET="$INFRA_DIR/.env"

force=false
for arg in "$@"; do
  case "$arg" in
    --force|-f) force=true ;;
    -h|--help) sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "unknown argument: $arg (use --force or --help)" >&2; exit 2 ;;
  esac
done

command -v openssl >/dev/null 2>&1 || { echo "error: openssl is required" >&2; exit 1; }
[[ -f "$EXAMPLE" ]] || { echo "error: $EXAMPLE not found" >&2; exit 1; }

if [[ -e "$TARGET" && "$force" != true ]]; then
  echo "infra/.env already exists; leaving it alone. Re-run with --force to replace it" >&2
  echo "(existing Docker volumes keep the old passwords, so also run: cd infra && docker compose down -v)." >&2
  exit 1
fi

hex() { openssl rand -hex "$1"; }
b64() { openssl rand -base64 "$1" | tr -d '\n'; }

# KEY=value pairs to substitute. Hex is used wherever the value ends up inside a URL or a shell
# command line (e.g. the Postgres password), base64 where the consumer expects it.
values=(
  "POSTGRES_PASSWORD=$(hex 24)"
  "GITEA_ADMIN_PASSWORD=$(hex 16)"
  "API_KEY_ENCRYPTION_SECRET=$(b64 32)"
)

tmp="$(mktemp "$INFRA_DIR/.env.XXXXXX")"
trap 'rm -f "$tmp"' EXIT
cp "$EXAMPLE" "$tmp"

for pair in "${values[@]}"; do
  key="${pair%%=*}"
  val="${pair#*=}"
  grep -q "^${key}=" "$tmp" || { echo "error: $key missing from .env.example" >&2; exit 1; }
  awk -v k="$key" -v v="$val" 'index($0, k "=") == 1 { print k "=" v; next } { print }' "$tmp" > "$tmp.new"
  mv "$tmp.new" "$tmp"
done

chmod 600 "$tmp"
mv "$tmp" "$TARGET"
trap - EXIT

echo "Wrote infra/.env with fresh secrets."
echo "GitHub App values were left as placeholders (optional; see SETUP.md)."
