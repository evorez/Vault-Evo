#!/usr/bin/env bash
# NIMBUS visual capture + interaction recording + performance measurement.
#
# Runs on the API 35 emulator with animations LEFT ON (the assertion suite in
# the shards turns them off; motion must be visible here).
#
# Two independent paths feed nimbus-artifacts/:
#   1. the capture/suite classes are run here and their PNGs are streamed out
#      of the app's sandbox with `run-as`;
#   2. the same classes also run inside the assertion shards, which pull the
#      app's external files dir directly with the shell user (that already
#      works) and upload it as evorez-vault-nimbus-screenshots-shard-<n>.  The
#      merge job downstream collects those.
#
# Every adb call is bounded: an unbounded adb after the emulator has gone away
# would hang the job until the workflow timeout.
set -u

# Log helper: defined BEFORE the adb resolution below, which reports through it.
# (It used to be defined after the first note() call, so on a shell without
# inherited functions the script aborted at line 29 with "note: command not
# found" before capturing anything.)
DIAG="nimbus-diag.txt"
: > "${DIAG}"
echo "[nimbus-log] capture collector log — written inside the emulator-runner script, so it survives the job's annotation cap." > nimbus-log.txt
note() {
  echo "$*"
  echo "$*" >> "${DIAG}"
  echo "$*" >> nimbus-log.txt
}

# Resolve adb explicitly: the emulator runner puts platform-tools on PATH for
# its own shell, but a sub-script can inherit an environment where plain `adb`
# is not resolvable, and every adb step here is guarded — so a missing binary
# would silently produce no screenshots.
ADB="$(command -v adb || true)"
if [ -z "${ADB}" ]; then
  for cand in "${ANDROID_HOME:-}/platform-tools/adb" "${ANDROID_SDK_ROOT:-}/platform-tools/adb" \
              "$HOME/Android/Sdk/platform-tools/adb" "/usr/local/lib/android/sdk/platform-tools/adb"; do
    if [ -n "${cand}" ] && [ -x "${cand}" ]; then ADB="${cand}"; break; fi
  done
fi
if [ -z "${ADB}" ]; then
  ADB="$(find / -maxdepth 6 -type f -name adb -perm -u+x 2>/dev/null | head -1)"
fi
note "[nimbus] adb -> ${ADB:-MISSING}"
[ -n "${ADB}" ] || { echo "[nimbus] FATAL: no adb binary found"; exit 1; }
export PATH="$(dirname "${ADB:-/usr/bin/adb}"):${PATH}"

PKG="in.evorez.vault.agent2"
# Prefer the package the harness actually installed (the debug variant's
# applicationId may be suffixed); fall back to the literal above.
if adb shell pm list packages in.evorez.vault >/dev/null 2>&1; then
  INSTALLED="$(adb shell pm list packages in.evorez.vault | tr -d '\r' | sed 's/^package://' | grep -v '\.test$' | head -1)"
  [ -n "${INSTALLED}" ] && PKG="${INSTALLED}"
fi
note "[nimbus] package -> ${PKG}"

OUT="nimbus-artifacts"
LOG="nimbus-visuals.log"
APPEND_LOG() { cat >> nimbus-log.txt; }
CAPTURE_DIR="/sdcard/Download/nimbus-shots"
mkdir -p "${OUT}" "${OUT}/reports"
: > "${OUT}/nimbus-capture-status.txt"

note "[nimbus] starting at $(date -u +%FT%TZ)"

# Keep animations on: the emulator runner's disable-animations is false here,
# but make it explicit in case the image ships with them off.
adb shell settings put global window_animation_scale 1 >/dev/null 2>&1 || true
adb shell settings put global transition_animation_scale 1 >/dev/null 2>&1 || true
adb shell settings put global animator_duration_scale 1 >/dev/null 2>&1 || true

# Clear anything a previous run left behind.
# The app writes into its own external files dir; the shell user cannot create
# anything under /sdcard/Download for a targetSdk-35 app.
timeout 30 adb shell "rm -rf /sdcard/Download/nimbus-shots" >/dev/null 2>&1 || true

# 1. Screenshots + performance measurement.
#
# Each capture test is its own Gradle invocation: the runner's job timeout has
# killed healthy runs twice, and a single all-in-one invocation lost every PNG
# when it was cut short.  One invocation per test means a partial run still
# leaves every frame that was rendered before the cut-off in the app's folder.
CAPTURE_TESTS=(
  "capturesOnboardingInEveryTheme"
  "capturesLockScreenInEveryTheme"
  "capturesEveryTabInEveryTheme"
  "capturesGeneratorSheetAndContextMenu"
  "capturesTheThreeOpticalTiers"
  "capturesAuthenticatorAndItemEditor"
)
note "[nimbus] capturing screenshots and measuring frames"
RUN_IDX=0
for method in "${CAPTURE_TESTS[@]}"; do
  RUN_IDX=$((RUN_IDX + 1))
  note "[nimbus] capture ${RUN_IDX}/${#CAPTURE_TESTS[@]}: ${method}"
  timeout 600 ./gradlew --no-daemon :app:connectedDebugAndroidTest --stacktrace \
    -Pandroid.testInstrumentationRunnerArguments.class="in.evorez.vault.app.VisualCaptureTest#${method}" \
    > "capture-${method}.log" 2>&1 || note "[nimbus] ${method} exited non-zero (continuing)"
  cat "capture-${method}.log" >> "${LOG}"
  note "[nimbus] ${method}: $(grep -E 'Finished [0-9]+ tests|Tests [0-9]+/[0-9]+ completed|BUILD (SUCCESSFUL|FAILED)' "capture-${method}.log" | tail -2 | tr '\n' ' ')"
  mkdir -p "${OUT}/reports/${method}"
  cp -R app/build/outputs/androidTest-results/connected "${OUT}/reports/${method}/" 2>/dev/null || true
  note "[nimbus] app dir after ${method}: $(timeout 45 adb shell "run-as ${PKG} ls /storage/emulated/0/Android/data/${PKG}/files/nimbus-shots 2>&1" | tr '\n' ' ' | cut -c1-200)"
done

note "[nimbus] measuring frames"
timeout 600 ./gradlew --no-daemon :app:connectedDebugAndroidTest --stacktrace \
  -Pandroid.testInstrumentationRunnerArguments.class="in.evorez.vault.app.PerformanceMeasurementTest" \
  > capture-perf.log 2>&1 || note "[nimbus] perf suite exited non-zero (continuing)"
cat capture-perf.log >> "${LOG}"
note "[nimbus] perf: $(grep -E 'Finished [0-9]+ tests|BUILD (SUCCESSFUL|FAILED)' capture-perf.log | tail -2 | tr '\n' ' ')"
mkdir -p "${OUT}/reports/perf"
cp -R app/build/outputs/androidTest-results/connected "${OUT}/reports/perf/" 2>/dev/null || true

# 2. Interaction recording: run the driver test with screenrecord in parallel.
note "[nimbus] recording interaction"
timeout 40 adb shell screenrecord --time-limit 26 --bit-rate 4000000 /sdcard/nimbus-interaction.mp4 >/dev/null 2>&1 &
REC_PID=$!
sleep 2
timeout 400 ./gradlew --no-daemon :app:connectedDebugAndroidTest --stacktrace \
  -Pandroid.testInstrumentationRunnerArguments.class="in.evorez.vault.app.VisualCaptureTest#interactionRecordingDriver" \
  > recording-run.log 2>&1 || note "[nimbus] interaction driver exited non-zero (continuing)"
cat recording-run.log >> "${LOG}"
sleep 3
wait "${REC_PID}" 2>/dev/null || true
timeout 60 adb pull /sdcard/nimbus-interaction.mp4 "${OUT}/nimbus-interaction.mp4" >/dev/null 2>&1 || true
timeout 30 adb shell rm -f /sdcard/nimbus-interaction.mp4 >/dev/null 2>&1 || true

# 3. Collect the rendered images and the perf report.
#
# The shell user CAN read /sdcard/Download/<dir> when the app created it, but
# cannot traverse /storage/emulated/0/Android/data/<pkg>/files.  So:
#   a) the app's own external files dir, streamed out with `run-as` + tar;
#   b) the shared copy the capture suite drops into /sdcard/Download/nimbus-shots.
# (a0) plain pull of the app's external files dir: works on the google_apis
#      emulator image the shards use (the assertion shards collect their PNGs
#      this exact way).
for dir in "/sdcard/Android/data/${PKG}/files/nimbus-shots" "/storage/emulated/0/Android/data/${PKG}/files/nimbus-shots"; do
  if timeout 30 adb shell ls "${dir}" >/dev/null 2>&1; then
    timeout 180 adb pull "${dir}" "${OUT}/shots-plain" >/dev/null 2>&1 || true
    note "[nimbus] pulled ${dir}: $(find "${OUT}/shots-plain" -type f 2>/dev/null | wc -l) file(s)"
    break
  fi
done
mkdir -p "${OUT}/shots"
timeout 120 adb exec-out "run-as ${PKG} tar -C /storage/emulated/0/Android/data/${PKG}/files/nimbus-shots -cf - ." > "${OUT}/shots.tar" 2>/dev/null || true
if ! tar -tf "${OUT}/shots.tar" >/dev/null 2>&1; then
  timeout 120 adb exec-out "run-as ${PKG} tar -C files/nimbus-shots -cf - ." > "${OUT}/shots.tar" 2>/dev/null || true
fi
if [ -s "${OUT}/shots.tar" ] && tar -tf "${OUT}/shots.tar" >/dev/null 2>&1; then
  tar -xf "${OUT}/shots.tar" -C "${OUT}/shots" 2>/dev/null || true
  note "[nimbus] streamed screenshots via run-as tar: $(ls "${OUT}/shots" | wc -l) file(s)"
else
  note "[nimbus] run-as tar produced no archive"
fi
rm -f "${OUT}/shots.tar"

# The shared folder the capture suite mirrors every PNG into: the shell user can
# read it, so it is the primary source.  Done last so it accounts for the whole
# capture run.
if timeout 30 adb shell ls "${CAPTURE_DIR}" >/dev/null 2>&1; then
  timeout 180 adb pull "${CAPTURE_DIR}" "${OUT}/shots-shared" >/dev/null 2>&1 || true
  note "[nimbus] pulled shared screenshots: $(find "${OUT}/shots-shared" -type f 2>/dev/null | wc -l) file(s)"
fi

# Flatten whatever was pulled into nimbus-artifacts/ for a predictable artifact.
for sub in shots shots-plain shots-shared; do
  if [ -d "${OUT}/${sub}" ]; then
    find "${OUT}/${sub}" -type f \( -name '*.png' -o -name '*.json' \) -exec mv -f {} "${OUT}/" \; 2>/dev/null || true
    rm -rf "${OUT}/${sub}"
  fi
done

ls -la "${OUT}" | sed -n '1,80p'
note "[nimbus] PNG files: $(find "${OUT}" -name '*.png' | wc -l)"
note "[nimbus] MP4 files: $(find "${OUT}" -name '*.mp4' | wc -l)"
[ -f "${OUT}/nimbus-perf.json" ] && cat "${OUT}/nimbus-perf.json" || echo "[nimbus] no perf report found"

# Nothing collected is reported, but is NOT a job failure: the assertion shards
# run the same capture classes and publish their PNGs as
# evorez-vault-nimbus-screenshots-shard-<n> (the merge job collects both).
PNG_COUNT=$(find "${OUT}" -name '*.png' | wc -l)
# Surface the capture's JUnit results and the app's own directory listing for
# the annotation step (those are what tell us whether the PNGs were written).
for xml in $(find "${OUT}/reports" -name 'TEST-*.xml' 2>/dev/null | sort); do
  note "[nimbus] $(basename "$xml"): $(grep -o 'tests="[0-9]*"\|failures="[0-9]*"\|errors="[0-9]*"\|skipped="[0-9]*"' "$xml" | head -4 | tr '\n' ' ')"
done
APPDIR_LIST="$(timeout 60 adb shell "run-as ${PKG} ls -la /storage/emulated/0/Android/data/${PKG}/files/nimbus-shots 2>&1" | tr '\n' ' ' | cut -c1-400)"
note "[nimbus] app dir listing: ${APPDIR_LIST}"
note "[nimbus] collected ${PNG_COUNT} PNG(s) in this job"
if [ "${PNG_COUNT}" -eq 0 ]; then
  echo "::warning title=nimbus-visuals::this job collected no screenshots (see the merged artifact and nimbus-visuals.log)"
fi
exit 0
