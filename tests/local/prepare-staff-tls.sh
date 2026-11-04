#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
umask 077
mkdir -p .local/tls
if [[ -e .local/tls/server.key || -e .local/tls/ca.key ]]; then
  echo 'TLS keys already exist. Existing keys were not changed.' >&2
  exit 1
fi
openssl req -x509 -newkey rsa:3072 -nodes -days 365 -subj '/CN=Cruise Portal Development CA' \
  -keyout .local/tls/ca.key -out .local/tls/ca.crt 2>/dev/null
openssl req -new -newkey rsa:3072 -nodes -subj '/CN=localhost' \
  -keyout .local/tls/server.key -out .local/tls/server.csr 2>/dev/null
cat > .local/tls/extensions.cnf <<'CONFIG'
subjectAltName=DNS:localhost,DNS:staff,IP:127.0.0.1,IP:::1
extendedKeyUsage=serverAuth
basicConstraints=CA:FALSE
CONFIG
openssl x509 -req -days 365 -in .local/tls/server.csr -CA .local/tls/ca.crt \
  -CAkey .local/tls/ca.key -CAcreateserial -extfile .local/tls/extensions.cnf \
  -out .local/tls/server.crt 2>/dev/null
chmod 644 .local/tls/server.crt .local/tls/ca.crt
