#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
# Key generation was explicitly authorized for local F-06 development.
python3 - "${1:-.local/secrets}" <<'PY'
import base64
import os
from pathlib import Path
import secrets
import sys

directory = Path(sys.argv[1])
directory.mkdir(parents=True, exist_ok=True, mode=0o700)
paths = [directory / 'staff-encryption.key', directory / 'staff-matching.key']
if any(path.exists() for path in paths):
    if all(path.is_file() for path in paths):
        print('Staff key files already exist. Preserved both files.')
        sys.exit(0)
    sys.exit('Staff key setup is incomplete. Restore the missing key before continuing.')
for path in paths:
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, 'wb') as output:
        output.write(base64.b64encode(secrets.token_bytes(32)) + b'\n')
print('Created two local staff key files. Keep them with the encrypted database backups.')
PY
