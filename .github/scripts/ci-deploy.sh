#!/usr/bin/env bash
# =====================================================================
#  ci-ci-deploy.sh – exécuté par GitHub Actions (sur le runner, PAS sur la VM)
#
#  1. prépare la clé SSH et la photo de la VM (known_hosts)
#  2. copie docker-compose.yml et ci-deploy.sh sur la VM
#  3. lance ci-deploy.sh sur la VM (le token ghcr.io passe par stdin)
#
#  Toutes les informations arrivent par des variables d'environnement,
#  définies dans le workflow (section env:).
# =====================================================================

set -euo pipefail

# --- 1. Variables obligatoires ---------------------------------------
: "${SSH_HOST:?SSH_HOST manquant}"
: "${SSH_USER:?SSH_USER manquant}"
: "${SSH_PRIVATE_KEY:?SSH_PRIVATE_KEY manquant}"
: "${SSH_KNOWN_HOSTS:?SSH_KNOWN_HOSTS manquant}"
: "${BACKEND_TAG:?BACKEND_TAG manquant}"
: "${GHCR_USER:?GHCR_USER manquant}"
: "${GHCR_TOKEN:?GHCR_TOKEN manquant}"


DEPLOY_DIR="${DEPLOY_DIR:-/opt/smoobu}"

# Dossiers : ce script et deploy.sh sont dans .github/scripts/,
# docker-compose.yml est à la racine du dépôt
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="${GITHUB_WORKSPACE:-$(git rev-parse --show-toplevel)}"

# --- 2. La clé du livreur et la photo de la maison -------------------
# Fichiers temporaires, supprimés automatiquement à la fin du script
KEY_FILE="$(mktemp)"
KNOWN_HOSTS_FILE="$(mktemp)"
trap 'rm -f "$KEY_FILE" "$KNOWN_HOSTS_FILE"' EXIT

printf '%s\n' "$SSH_PRIVATE_KEY" > "$KEY_FILE"     # \n final : évite "error in libcrypto"
chmod 600 "$KEY_FILE"
printf '%s\n' "$SSH_KNOWN_HOSTS" > "$KNOWN_HOSTS_FILE"

SSH_OPTS=(
  -i "$KEY_FILE"
  -o UserKnownHostsFile="$KNOWN_HOSTS_FILE"
  -o StrictHostKeyChecking=yes        # refuse si la VM ne correspond pas à la photo
  -o BatchMode=yes                    # jamais de question interactive
)
SSH_USER="$(printf '%s' "$SSH_USER" | tr -d '[:space:]')"
SSH_HOST="$(printf '%s' "$SSH_HOST" | tr -d '[:space:]')"
TARGET="$SSH_USER@$SSH_HOST"

# --- 3. Apporter les fichiers sur la VM ------------------------------
echo "==> Copie de docker-compose.yml et deploy.sh vers $TARGET:$DEPLOY_DIR"
scp "${SSH_OPTS[@]}" \
  "$REPO_ROOT/docker-compose.yml" \
  "$SCRIPT_DIR/deploy.sh" \
  "$TARGET:$DEPLOY_DIR/"

# --- 4. Lancer le déploiement sur la VM ------------------------------
#  $BACKEND_TAG et GHCR_USER sont des parametres $1 et $2 du fichier $1 et $2
echo "==> Lancement de deploy.sh sur la VM (tag $BACKEND_TAG)"
printf '%s' "$GHCR_TOKEN" | ssh "${SSH_OPTS[@]}" "$TARGET" \
  "bash '$DEPLOY_DIR/deploy.sh' '$BACKEND_TAG' '$GHCR_USER'"

echo "==> Terminé"

