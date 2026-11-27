#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
if (( $# != 0 )); then
  echo 'ERROR: This script accepts no arguments.' >&2
  exit 1
fi
mkdir -p .local/menu-samples
docker build --target test -t cruise-portal-menu-samples backend
docker run --rm --entrypoint sh -v "$PWD/.local/menu-samples:/samples" cruise-portal-menu-samples -ec \
  'mvn -q test-compile dependency:build-classpath -Dmdep.outputFile=/tmp/menu-classpath; exec java -Djava.awt.headless=true -cp "target/test-classes:target/classes:$(cat /tmp/menu-classpath)" com.cruiseportal.dining.MenuSampleWriter /samples'
