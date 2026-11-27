#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
# Creates the passenger PIN lookup key (F-09 Decision 2) when it is missing. An existing key stays unchanged.
python3 - "${1:-.local/secrets}" <<'PY'
import base64
import os
from pathlib import Path
import secrets
import sys

directory = Path(sys.argv[1])
directory.mkdir(parents=True, exist_ok=True, mode=0o700)
path = directory / 'passenger-pin-lookup.key'
if path.exists():
    print('The passenger PIN lookup key already exists. Preserved the file.')
    sys.exit(0)
descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
with os.fdopen(descriptor, 'wb') as output:
    output.write(base64.b64encode(secrets.token_bytes(32)) + b'\n')
print('Created the passenger PIN lookup key. Keep it with the database backups.')
PY
