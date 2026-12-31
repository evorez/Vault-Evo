#!/usr/bin/env bash
# Run the instrumented suite on the booted emulator.
#
# Invoked by .github/workflows/device-verification.yml from inside the
# android-emulator-runner `script` block. Kept in a file (and run with an
# explicit `bash`) because the runner executes its script under `/bin/sh`,
# which is dash on the GitHub-hosted runners; dash aborts on `set -o pipefail`
# and does not reliably honour backslash continuations in inline scripts.
#
# Usage: run-device-tests.sh <shard-index> <shard-count>
set -u

SHARD_INDEX="${1:?shard index required}"
SHARD_COUNT="${2:?shard count required}"
LOG="device-test.log"
STATUS="device-test.status"
SENTINEL="device-script-started.txt"

echo "emulator-script-started $(date -u +%FT%TZ) shard=${SHARD_INDEX}/${SHARD_COUNT}" > "${SENTINEL}"
echo "[run-device-tests] shard ${SHARD_INDEX}/${SHARD_COUNT}, log -> ${LOG}"

set -o pipefail
set -x
./gradlew --no-daemon connectedDebugAndroidTest --stacktrace \
  -Pandroid.testInstrumentationRunnerArguments.numShards="${SHARD_COUNT}" \
  -Pandroid.testInstrumentationRunnerArguments.shardIndex="${SHARD_INDEX}" \
  2>&1 | tee "${LOG}"
RC=$?
set +x

echo "${RC}" > "${STATUS}"
echo "[run-device-tests] gradle exit code ${RC}"
exit "${RC}"
