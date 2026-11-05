#!/bin/sh
set -eu
# This branch is enabled only in disposable verification containers.
if [ "${STAFF_DISPOSABLE_KEYS:-false}" = true ]; then
  umask 077
  export STAFF_IDENTITY_ENCRYPTION_KEY_FILE=/tmp/disposable-staff-encryption.key
  export STAFF_IDENTITY_MATCHING_KEY_FILE=/tmp/disposable-staff-matching.key
  head -c 32 /dev/urandom | base64 > "$STAFF_IDENTITY_ENCRYPTION_KEY_FILE"
  head -c 32 /dev/urandom | base64 > "$STAFF_IDENTITY_MATCHING_KEY_FILE"
fi
exec "$@"
