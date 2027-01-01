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

# ---------------------------------------------------------------------------
# NIMBUS interaction recording (shard 0 only, after the assertion suite).
#
# The visual driver test performs genuine tab switches and a drag across the
# liquid navigation bar; screenrecord captures the device while it runs so the
# artifact contains a real interaction recording (not a re-encoded slideshow).
# Every step is bounded and failure here never changes the suite's exit code.
# ---------------------------------------------------------------------------
if [ "${SHARD_INDEX}" = "0" ]; then
    echo "[run-device-tests] NIMBUS interaction recording"
    STATE_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
    OUT_DIR="${STATE_ROOT}/device-artifacts/nimbus"
    mkdir -p "${OUT_DIR}"
    # Cap the capture at 24 s; the driver test runs ~9 s of interaction.
    timeout 40 adb shell screenrecord --time-limit 24 --bit-rate 4000000 --size 720x1560 /sdcard/nimbus-interaction.mp4 >/dev/null 2>&1 &
    REC_PID=$!
    sleep 2
    DRIVER_ARGS=(android.testInstrumentationRunnerArguments.class=in.evorez.vault.app.VisualCaptureTest#interactionRecordingDriver)
    timeout 240 ./gradlew --no-daemon connectedDebugAndroidTest --stacktrace "${DRIVER_ARGS[@]}" \
      >> "${LOG}" 2>&1 || echo "[run-device-tests] interaction driver finished non-zero"
    sleep 3
    wait "${REC_PID}" 2>/dev/null || true
    timeout 60 adb pull /sdcard/nimbus-interaction.mp4 "${OUT_DIR}/nimbus-interaction.mp4" >/dev/null 2>&1 || true
    timeout 30 adb shell rm -f /sdcard/nimbus-interaction.mp4 >/dev/null 2>&1 || true
    ls -la "${OUT_DIR}" 2>/dev/null || true
fi
exit "${RC}"
