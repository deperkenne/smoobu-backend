#!/usr/bin/env bash
# =============================================================================
#  deploy.sh — Remote deployment (runs ON THE SERVER, invoked by ci-deploy.sh)
#
#  Usage:  echo "$GHCR_TOKEN" | bash deploy.sh <BACKEND_TAG> <GHCR_USER>
#
#  Arguments:
#    <BACKEND_TAG>  Image tag to deploy (commit SHA produced by the CI build)
#    <GHCR_USER>    GitHub username used to authenticate against ghcr.io
#
#  The ghcr.io token is read from stdin so it never appears in the process
#  list (`ps`) or in shell history.
#
#  The script fails fast on the first error, unset variable or failed
#  pipeline stage (set -euo pipefail). If the image pull fails, the running
#  containers are left untouched.
# =============================================================================

set -euo pipefail

# The script is copied into the deployment directory by ci-deploy.sh, so its
# own location is the application directory (holds docker-compose.yml and .env).
APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="$APP_DIR/.env"

# --- 1. Input validation -----------------------------------------------------
if [ $# -ne 2 ]; then
  echo "Usage: echo \"\$TOKEN\" | bash deploy.sh <BACKEND_TAG> <GHCR_USER>" >&2
  exit 1
fi

BACKEND_TAG="$1"
GHCR_USER="$2"
GHCR_TOKEN="$(cat)"     # Read from stdin (kept out of argv on purpose)

if [ -z "$GHCR_TOKEN" ]; then
  echo "ERROR: no registry token received on stdin" >&2
  exit 1
fi

cd "$APP_DIR"

# The .env file holds runtime secrets and is provisioned by Terraform;
# it is never shipped by the CI pipeline.
if [ ! -f "$ENV_FILE" ]; then
  echo "ERROR: $ENV_FILE not found (it must be provisioned by Terraform)" >&2
  exit 1
fi

# Pin the image version
# Updates BACKEND_TAG in .env (or appends it if missing). docker-compose.yml
# references it as ${BACKEND_TAG}, which pins the exact image to run.
# Only this line is modified; all other .env entries are preserved.
echo "==> BACKEND_TAG=$BACKEND_TAG"
if grep -q '^BACKEND_TAG=' "$ENV_FILE"; then
  sed -i "s/^BACKEND_TAG=.*/BACKEND_TAG=$BACKEND_TAG/" "$ENV_FILE"
else
  echo "BACKEND_TAG=$BACKEND_TAG" >> "$ENV_FILE"
fi

# Registry authentication ----------------------------------------------
# The backend image is private: the server must authenticate against ghcr.io
# before it can pull it. The token is short-lived (valid for the CI job only).
echo "==> Logging in to ghcr.io"
echo "$GHCR_TOKEN" | docker login ghcr.io -u "$GHCR_USER" --password-stdin

#  Pull and restart
# docker compose reads docker-compose.yml from the current directory and
# interpolates variables from .env, e.g.:
#   image: ${BACKEND_IMAGE}:${BACKEND_TAG}
#   -> ghcr.io/<owner>/<image>:<commit-sha>
# Images are pulled first while the current containers keep serving traffic;
# only containers whose image or configuration changed are then recreated.
echo "Pulling images"
docker compose pull

# Prints Keycloak's healthcheck results: status, number of consecutive failed
# probes, the last probes (Docker keeps the 5 most recent) and the container logs.
# Never fails, so it can run on the error path.
keycloak_health() {
  local container=keycloak   # container_name in docker-compose.yml (the service is "Keycloak")
  echo "==> Keycloak health"
  docker inspect --format \
    'Status: {{.State.Health.Status}} | consecutive failed probes: {{.State.Health.FailingStreak}}' \
    "$container" || true
  docker inspect --format \
    '{{range .State.Health.Log}}{{.Start}}  exit={{.ExitCode}}  {{.Output}}{{"\n"}}{{end}}' \
    "$container" || true
  echo "==> Keycloak logs (last 50 lines)"
  docker logs --tail 50 "$container" 2>&1 || true
}

# The backend waits for a healthy Keycloak (depends_on: service_healthy):
# if Keycloak never becomes healthy, "up" fails and the diagnostics are printed.
echo "Restarting containers"
if ! docker compose up -d --remove-orphans; then
  keycloak_health
  docker logout ghcr.io > /dev/null
  echo "ERROR: containers failed to start" >&2
  exit 1
fi
keycloak_health

# Removes the stored registry credentials and dangling images to free disk space.
docker logout ghcr.io > /dev/null
docker image prune -f > /dev/null

echo " Deployment completed"
docker compose ps
