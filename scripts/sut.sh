#!/usr/bin/env bash
set -euo pipefail

ACTION="${1:-up}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
COMPOSE_FILE="${SCRIPT_DIR}/../docker/docker-compose.yml"
ENV_FILE="${SCRIPT_DIR}/../.env"
ENV_ARGS=()
if [[ -f "${ENV_FILE}" ]]; then
  ENV_ARGS=(--env-file "${ENV_FILE}")
fi

case "${ACTION}" in
  up)
    docker compose ${ENV_ARGS[@]+"${ENV_ARGS[@]}"} -f "${COMPOSE_FILE}" up -d --build --wait --remove-orphans
    ;;
  status)
    docker compose ${ENV_ARGS[@]+"${ENV_ARGS[@]}"} -f "${COMPOSE_FILE}" ps
    ;;
  reset)
    docker compose ${ENV_ARGS[@]+"${ENV_ARGS[@]}"} -f "${COMPOSE_FILE}" down -v --remove-orphans
    docker compose ${ENV_ARGS[@]+"${ENV_ARGS[@]}"} -f "${COMPOSE_FILE}" up -d --build --wait --remove-orphans
    ;;
  down)
    docker compose ${ENV_ARGS[@]+"${ENV_ARGS[@]}"} -f "${COMPOSE_FILE}" down -v --remove-orphans
    ;;
  *)
    echo "Usage: $0 {up|status|reset|down}" >&2
    exit 1
    ;;
esac
