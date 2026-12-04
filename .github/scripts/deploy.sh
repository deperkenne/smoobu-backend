#!/usr/bin/env bash
# =====================================================================
#  deploy.sh – exécuté SUR LA VM par GitHub Actions
#
#  Usage :  echo "$GHCR_TOKEN" | bash deploy.sh <BACKEND_TAG> <GHCR_USER>
#
#  - <BACKEND_TAG> : tag de l'image à lancer (le SHA du commit)
#  - <GHCR_USER>   : utilisateur GitHub pour se connecter à ghcr.io
#  - le token ghcr.io arrive par l'entrée standard (stdin),
#    pour ne jamais apparaître dans la liste des processus
# =====================================================================

set -euo pipefail

APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="$APP_DIR/.env"

# --- 1. Lecture des paramètres ---------------------------------------
if [ $# -ne 2 ]; then
  echo "Usage : echo \"\$TOKEN\" | bash deploy.sh <BACKEND_TAG> <GHCR_USER>" >&2
  exit 1
fi

BACKEND_TAG="$1"
GHCR_USER="$2"
GHCR_TOKEN="$(cat)"     # lu depuis stdin

if [ -z "$GHCR_TOKEN" ]; then
  echo "ERREUR : aucun token reçu sur l'entrée standard" >&2
  exit 1
fi

cd "$APP_DIR"

if [ ! -f "$ENV_FILE" ]; then
  echo "ERREUR : $ENV_FILE introuvable (il doit être créé par Terraform)" >&2
  exit 1
fi

# --- 2. Mise à jour de BACKEND_TAG dans le .env ----------------------
echo "==> BACKEND_TAG=$BACKEND_TAG"
if grep -q '^BACKEND_TAG=' "$ENV_FILE"; then
  cd /home/userkenne/app
  grep -n "BACKEND_" .env
  sed -i "s/^BACKEND_TAG=.*/BACKEND_TAG=$BACKEND_TAG/" "$ENV_FILE"
else
  echo "BACKEND_TAG=$BACKEND_TAG" >> "$ENV_FILE"
fi

# --- 3. Connexion à ghcr.io (image privée) ---------------------------
# telecharge l'image dans l'entrepot ferme a cle (ghcr.io)
echo "==> Connexion à ghcr.io"
echo "$GHCR_TOKEN" | docker login ghcr.io -u "$GHCR_USER" --password-stdin

# --- 4. Téléchargement et redémarrage --------------------------------
# il li docker-compose.yml  dans le dossier courant
# il remplace les variables par les valeurs du .env . image: ghcr.io/kenne/ddclean-backend:${BACKEND_TAG}
# devient ghcr.io/votre-compte/ddclean-backend:a1b2c3d…, le tag que le sed vient d'écrire.
echo "==> Téléchargement des images"
docker compose pull

echo "==> Redémarrage des conteneurs"
docker compose up -d --remove-orphans

# --- 5. Nettoyage ----------------------------------------------------
docker logout ghcr.io > /dev/null
docker image prune -f > /dev/null

echo "==> Déploiement terminé"
docker compose ps
