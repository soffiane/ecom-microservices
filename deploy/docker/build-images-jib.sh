#!/usr/bin/env bash
# Build les images Docker de tous les services avec Jib (soffiane/<module>, config jib-maven-plugin de chaque pom).
# Usage, depuis n'importe quel répertoire : deploy/docker/build-images-jib.sh [arguments Maven]
#   par défaut : jib:dockerBuild (image dans le Docker local), tests ignorés
#   JIB_GOAL=build deploy/docker/build-images-jib.sh   → pousse sur Docker Hub (docker login avec un PAT requis)
# S'arrête au premier module en échec.
set -euo pipefail

# racine du dépôt déduite de l'emplacement du script : fonctionne quel que soit le répertoire courant
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
GOAL="${JIB_GOAL:-dockerBuild}"

MODULES=(config-server eureka gateway product user order notification)

for module in "${MODULES[@]}"; do
  echo "==> jib:$GOAL $module"
  # compile suffit : Jib construit l'image à partir des classes et des dépendances, sans jar
  (cd "$ROOT/$module" && sh ./mvnw -DskipTests compile "jib:$GOAL" "$@")
done

echo "==> images construites (jib:$GOAL) :"
for module in "${MODULES[@]}"; do
  echo "  soffiane/$module"
done
