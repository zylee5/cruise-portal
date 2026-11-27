#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
umask 077
mkdir -p .local/tls
# passenger.localhost gives the local passenger portal its own host name, so a browser password manager
# does not offer staff logins saved for localhost on the passenger PIN field.
names='DNS:localhost,DNS:passenger.localhost,DNS:staff,DNS:passenger,IP:127.0.0.1,IP:::1'

issue_server_certificate() {
  openssl req -new -newkey rsa:3072 -nodes -subj '/CN=localhost' \
    -keyout .local/tls/server.key -out .local/tls/server.csr 2>/dev/null
  printf 'subjectAltName=%s\nextendedKeyUsage=serverAuth\nbasicConstraints=CA:FALSE\n' "$names" > .local/tls/extensions.cnf
  openssl x509 -req -days 365 -in .local/tls/server.csr -CA .local/tls/ca.crt \
    -CAkey .local/tls/ca.key -CAserial .local/tls/ca.srl -CAcreateserial -extfile .local/tls/extensions.cnf \
    -out .local/tls/server.crt 2>/dev/null
  chmod 644 .local/tls/server.crt .local/tls/ca.crt
}

if [[ -e .local/tls/server.key || -e .local/tls/ca.key ]]; then
  # F-09 added the passenger host names. Reissue only the server certificate with the existing CA.
  # The CA key and the CA certificate stay unchanged, so existing browser trust remains valid.
  if [[ -f .local/tls/ca.key && -f .local/tls/ca.crt && -f .local/tls/server.crt ]] \
    && ! openssl x509 -in .local/tls/server.crt -noout -text 2>/dev/null | grep -q 'DNS:passenger.localhost'; then
    issue_server_certificate
    echo 'Reissued the server certificate with the passenger host names. The CA was not changed.'
    exit 0
  fi
  echo 'TLS keys already exist. Existing keys were not changed.' >&2
  exit 1
fi
openssl req -x509 -newkey rsa:3072 -nodes -days 365 -subj '/CN=Cruise Portal Development CA' \
  -keyout .local/tls/ca.key -out .local/tls/ca.crt 2>/dev/null
issue_server_certificate
