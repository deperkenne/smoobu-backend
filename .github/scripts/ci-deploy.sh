#!/usr/bin/env bash
# =============================================================================
#  ci-deploy.sh — Deployment driver (runs on the GitHub Actions runner, NOT on the VM)
#
#  Responsibilities:
#    1. Materialize the SSH private key and the server's known_hosts entry
#       into short-lived temporary files.
#    2. Upload docker-compose.yml and deploy.sh to the target server (scp).
#    3. Execute deploy.sh remotely (ssh). The ghcr.io token is streamed via
#       stdin so it never appears in the remote process list or in the logs.
#
#  Inputs are provided exclusively through environment variables set by the
#  calling workflow step (env:). See the "Required inputs" section below.
#
#  Exit behaviour: fails fast on the first error, unset variable or failed
#  pipeline stage (set -euo pipefail), which marks the GitHub job as failed.
# =============================================================================

set -euo pipefail

# Required inputs ------------------------------------------------------
# Abort immediately with an explicit message if any required input is missing
# or empty, instead of failing later with an obscure SSH/Docker error.
: "${SSH_HOST:?SSH_HOST is not set}"
: "${SSH_USER:?SSH_USER is not set}"
: "${SSH_PRIVATE_KEY:?SSH_PRIVATE_KEY is not set}"
: "${SSH_KNOWN_HOSTS:?SSH_KNOWN_HOSTS is not set}"
: "${BACKEND_TAG:?BACKEND_TAG is not set}"
: "${GHCR_USER:?GHCR_USER is not set}"
: "${GHCR_TOKEN:?GHCR_TOKEN is not set}"


# Remote deployment directory (holds docker-compose.yml and .env).
# Defaults to /opt/smoobu when not provided by the environment.
DEPLOY_DIR="${DEPLOY_DIR:-/opt/smoobu}"

# Path resolution:
#   - SCRIPT_DIR : directory of this script (.github/scripts/), where deploy.sh lives
#   - REPO_ROOT  : repository root, where docker-compose.yml lives. Uses the
#                  workspace provided by GitHub Actions, or falls back to Git
#                  when the script is run locally.
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="${GITHUB_WORKSPACE:-$(git rev-parse --show-toplevel)}"

# SSH credentials and host verification -------------------------------
# Secrets are written to temporary files that are removed on exit,
# whether the script succeeds or fails (trap on EXIT).
KEY_FILE="$(mktemp)"
KNOWN_HOSTS_FILE="$(mktemp)"
trap 'rm -f "$KEY_FILE" "$KNOWN_HOSTS_FILE"' EXIT

printf '%s\n' "$SSH_PRIVATE_KEY" > "$KEY_FILE"     # Trailing newline required by OpenSSH ("error in libcrypto" otherwise)
chmod 600 "$KEY_FILE"                              # OpenSSH rejects private keys readable by other users
printf '%s\n' "$SSH_KNOWN_HOSTS" > "$KNOWN_HOSTS_FILE"

# Shared SSH options, reused by both scp and ssh to keep behaviour consistent.
SSH_OPTS=(
  -i "$KEY_FILE"
  -o UserKnownHostsFile="$KNOWN_HOSTS_FILE"
  -o StrictHostKeyChecking=yes        # Refuse to connect if the server's host key does not match (MITM protection)
  -o BatchMode=yes                    # Never prompt: fail instead of hanging the CI job
  -o ConnectTimeout=15          # Give up if the server does not answer within 15 s
  -o ServerAliveInterval=30     # Detect a dead connection during long remote commands
)

# Defensive normalization: strip stray whitespace/newlines that may have been
# introduced when the secrets were created (common with copy-paste).
SSH_USER="$(printf '%s' "$SSH_USER" | tr -d '[:space:]')"
SSH_HOST="$(printf '%s' "$SSH_HOST" | tr -d '[:space:]')"
TARGET="$SSH_USER@$SSH_HOST"

# Upload deployment artifacts -----------------------------------------
# docker-compose.yml is versioned in the repository; .env is NOT transferred
# (it is provisioned on the server by Terraform and holds the secrets).
echo "Uploading docker-compose.yml and deploy.sh to $TARGET:$DEPLOY_DIR"
scp "${SSH_OPTS[@]}" \
  "$REPO_ROOT/docker-compose.yml" \
  "$SCRIPT_DIR/deploy.sh" \
  "$TARGET:$DEPLOY_DIR/"

# Remote deployment ----------------------------------------------------
# deploy.sh receives:
#   $1    : BACKEND_TAG  - image tag to deploy (commit SHA)
#   $2    : GHCR_USER    - registry username
#   stdin : GHCR_TOKEN   - registry token (kept out of argv on purpose,
#                          since command-line arguments are visible via `ps`)
echo "Running deploy.sh on the server (tag $BACKEND_TAG)"
printf '%s' "$GHCR_TOKEN" | ssh "${SSH_OPTS[@]}" "$TARGET" \
  "bash '$DEPLOY_DIR/deploy.sh' '$BACKEND_TAG' '$GHCR_USER'"

echo "Deployment completed"
