#!/bin/bash
# First-boot script of the server (F-10 contract, Decision 8a).
# It installs only Docker and a pinned Docker Compose plugin. It runs one time, at the first start.
# Terraform ignores later changes to this file. A change has no effect on the running server.
set -euo pipefail

COMPOSE_VERSION='v5.7.1'
COMPOSE_SHA256='f2f49f903240895fa764c0dca3a14548b754ad9426f6b609ccaf55ec5a3aa2a5' # docker-compose-linux-aarch64

dnf install -y docker
systemctl enable --now docker

download=$(mktemp)
curl -fsSL -o "$download" "https://github.com/docker/compose/releases/download/${COMPOSE_VERSION}/docker-compose-linux-aarch64"
echo "${COMPOSE_SHA256}  ${download}" | sha256sum -c -
install -D -m 0755 "$download" /usr/local/lib/docker/cli-plugins/docker-compose
rm -f "$download"

docker compose version
