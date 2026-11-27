#!/usr/bin/env bash
# Run on the host. The backend mounts this directory read-only.
set -euo pipefail
umask 077
role=${1:?Missing menu role}
directory=/opt/cruise-portal/menu-identity
install -d -m 0711 "$directory"
session=$(mktemp "$directory/.session.XXXXXX")
trap 'rm -f -- "$session"' EXIT
# JMESPath uses backticks for the numeric version literal.
# shellcheck disable=SC2016
aws sts assume-role --region ap-southeast-1 --role-arn "$role" --role-session-name menu-storage \
  --duration-seconds 3600 \
  --query 'Credentials.{Version:`1`,AccessKeyId:AccessKeyId,SecretAccessKey:SecretAccessKey,SessionToken:SessionToken,Expiration:Expiration}' \
  --output json >"$session"
chown 10001:10001 "$session"
chmod 0400 "$session"
mv -f "$session" "$directory/session.json"
config=$(mktemp "$directory/.config.XXXXXX")
trap 'rm -f -- "$session" "$config"' EXIT
printf '%s\n' '[default]' 'credential_process = /bin/cat /run/menu-identity/session.json' >"$config"
chmod 0444 "$config"
mv -f "$config" "$directory/config"
