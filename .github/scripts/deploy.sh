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

echo "Restarting containers"
docker compose up -d --remove-orphans
docker inspect --format '{{json .State.Health}}' Keycloak | python3 -m json.tool

# Removes the stored registry credentials and dangling images to free disk space.
docker logout ghcr.io > /dev/null
docker image prune -f > /dev/null

echo " Deployment completed"
docker compose ps
