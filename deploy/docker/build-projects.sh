#!/usr/bin/env bash
# Build les jars de tous les services (chaque module est un projet Maven indépendant, pas de POM racine),
# puis leurs images Docker, et propose de lancer les conteneurs.
# Usage, depuis la racine du projet : deploy/docker/build-projects.sh [arguments Maven]
#   ex. deploy/docker/build-projects.sh -DskipTests   (les tests Testcontainers demandent Docker et sont lents)
# À la fin, propose de lancer docker compose up -d (o/N).
set -euo pipefail

# racine du dépôt déduite de l'emplacement du script : fonctionne quel que soit le répertoire courant
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"

# config-server et eureka d'abord, comme l'ordre de démarrage (l'ordre n'a pas d'effet sur le build)
MODULES=(config-server eureka gateway product user order notification)

for module in "${MODULES[@]}"; do
  echo "==> build $module"
  (cd "$ROOT/$module" && sh ./mvnw clean package "$@")
done

echo "==> jars construits :"
for module in "${MODULES[@]}"; do
  ls "$ROOT/$module"/target/*.jar
done

# images des services (sections build: du compose) ; les images publiques (kafka, redis…) ne sont pas concernées
echo "==> docker compose build"
docker compose -f "$ROOT/docker-compose.yaml" build

# non par défaut ; sans entrée (CI, stdin fermé) read échoue → réponse vide → non
read -r -p "Lancer les conteneurs (docker compose up -d) ? [o/N] " answer || answer=""
case "$answer" in
  [oOyY]*)
    # recrée seulement les conteneurs dont l'image ou la config a changé
    docker compose -f "$ROOT/docker-compose.yaml" up -d
    ;;
  *)
    echo "Conteneurs non lancés (docker compose up -d pour le faire plus tard)"
    ;;
esac
