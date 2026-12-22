#!/usr/bin/env bash
set -euo pipefail

# Runs scripts/ui-smoke-test.mjs in Playwright's browser image, against the web UI in target/classes
# (what gets packaged). Build first: mvn process-resources
# Usage:
#   scripts/ui-smoke-test.sh
# Screenshots of failed checks end up in target/ui-smoke-test/.
#
# Files are copied in and out rather than mounted: on Jenkins the Docker daemon is the host's and can't see the
# agent's workspace. Everything runs inside the container, so it needs no network or published ports.

cd "$(dirname "$0")/.."

# The image ships the browser build that this exact playwright-core version expects.
VERSION="$(sed -n 's/.*"playwright-core": "\([0-9.]*\)".*/\1/p' package.json)"
IMAGE="mcr.microsoft.com/playwright:v${VERSION:?playwright-core must be pinned in package.json}-noble"

for required in target/classes/static/built/bundle.js target/classes/templates/index.html node_modules/playwright-core; do
  [[ -e "${required}" ]] || { echo "Missing ${required}: run 'mvn process-resources' first" >&2; exit 2; }
done

rm -rf target/ui-smoke-test
docker pull --quiet "${IMAGE}"
CONTAINER="$(docker create --init --network none --shm-size 512m --memory 2g --workdir /work "${IMAGE}" \
  timeout 180 node ui-smoke-test.mjs static index.html /tmp/ui-smoke-test)"
trap 'docker rm --force "${CONTAINER}" >/dev/null' EXIT

STAGING="$(mktemp -d)"
mkdir -p "${STAGING}/node_modules"
cp -r target/classes/static target/classes/templates/index.html scripts/ui-smoke-test.mjs "${STAGING}/"
cp -r node_modules/playwright-core "${STAGING}/node_modules/"
chmod 755 "${STAGING}"
docker cp --quiet "${STAGING}/." "${CONTAINER}:/work"
rm -rf "${STAGING}"

STATUS=0
docker start --attach "${CONTAINER}" || STATUS=$?
if [[ "${STATUS}" -ne 0 ]]; then
  docker cp --quiet "${CONTAINER}:/tmp/ui-smoke-test" target/ 2>/dev/null || true
fi
exit "${STATUS}"
