#!/usr/bin/env bash
# Crée le Secret ecom-env du namespace ecom-test (une seule fois) : bases locales, mots de passe aléatoires, rien d'affiché.
# KEYCLOAK_APP_CLIENT_UID est repris de ecom (même realm importé => même UUID du client oauth2-pkce).
# Le mot de passe du compte acceptance est aussi déposé dans Jenkins (credential acceptance-password au redémarrage).
set -euo pipefail
export MSYS_NO_PATHCONV=1   # Git Bash : ne pas convertir RABBITMQ_VIRTUAL_HOST=/ en chemin Windows
if kubectl -n ecom-test get secret ecom-env >/dev/null 2>&1; then echo "Secret ecom-test/ecom-env déjà présent : rien à faire"; exit 0; fi
rand() { head -c 48 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 24; }
uid=$(kubectl -n ecom get secret ecom-env -o jsonpath='{.data.KEYCLOAK_APP_CLIENT_UID}' | base64 -d)
acceptance=$(rand)
kubectl create namespace ecom-test --dry-run=client -o yaml | kubectl apply -f - >/dev/null
kubectl -n ecom-test create secret generic ecom-env \
  --from-literal=POSTGRES_PRODUCT_URL=jdbc:postgresql://postgres:5432/product \
  --from-literal=POSTGRES_ORDER_URL='jdbc:postgresql://postgres:5432/postgres?currentSchema=order_service' \
  --from-literal=POSTGRES_USERNAME=ecom \
  --from-literal=POSTGRES_PASSWORD="$(rand)" \
  --from-literal=MONGODB_URI=mongodb://mongo:27017/user \
  --from-literal=RABBITMQ_HOST=rabbitmq \
  --from-literal=RABBITMQ_PORT=5672 \
  --from-literal=RABBITMQ_USERNAME=ecom \
  --from-literal=RABBITMQ_PASSWORD="$(rand)" \
  --from-literal=RABBITMQ_VIRTUAL_HOST=/ \
  --from-literal=KEYCLOAK_URL=http://keycloak:8080 \
  --from-literal=KEYCLOAK_REALM=ecom-app \
  --from-literal=KEYCLOAK_ADMIN_CLIENT_ID=admin-cli \
  --from-literal=KEYCLOAK_ADMIN_USERNAME=user-service-admin \
  --from-literal=KEYCLOAK_ADMIN_PASSWORD="$(rand)" \
  --from-literal=KEYCLOAK_APP_CLIENT_UID="$uid" \
  --from-literal=KC_BOOTSTRAP_ADMIN_USERNAME=admin \
  --from-literal=KC_BOOTSTRAP_ADMIN_PASSWORD="$(rand)" \
  --from-literal=ACCEPTANCE_PASSWORD="$acceptance" >/dev/null
echo "Secret ecom-test/ecom-env créé"
if docker inspect jenkins >/dev/null 2>&1; then
  printf %s "$acceptance" | docker exec -i jenkins sh -c 'mkdir -p /var/jenkins_home/.secrets && cat > /var/jenkins_home/.secrets/acceptance-password'
  echo "mot de passe du compte acceptance déposé dans Jenkins (docker restart jenkins pour créer le credential)"
fi
