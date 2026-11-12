#!/usr/bin/env bash
# Print "true" when every file changed between BASE and HEAD is documentation, otherwise "false".
# Documentation: files under docs/ or .impeccable/, and files that end in .md.
# An empty change or a git error prints "false", so full verification runs.
set -uo pipefail
cd "$(dirname "$0")/../.." || exit 2

if (( $# != 2 )); then
  echo 'Usage: bash tests/ci/docs-only.sh BASE HEAD' >&2
  exit 2
fi

if ! changed=$(git diff --name-only "$1" "$2" 2>/dev/null); then
  echo false
  exit 0
fi

if [[ -z "$changed" ]] || printf '%s\n' "$changed" | grep -qvE '^(docs/|\.impeccable/)|\.md$'; then
  echo false
else
  echo true
fi
