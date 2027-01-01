#!/usr/bin/env bash
# NIMBUS visual capture + interaction recording + performance measurement.
#
# Runs only the VisualCaptureTest and PerformanceMeasurementTest classes on the
# API 35 emulator with animations LEFT ON (the assertion suite turns them off;
# motion must be visible here).  Rendered PNGs land in the app's external files
# dir and are pulled into nimbus-artifacts/.  Every adb call is bounded.
set -u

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
echo "[nimbus] adb -> ${ADB:-MISSING}"
[ -n "${ADB}" ] || { echo "[nimbus] FATAL: no adb binary found"; exit 1; }
export PATH="$(dirname "${ADB:-/usr/bin/adb}"):${PATH}"

PKG="in.evorez.vault.agent2"
# Prefer the package the harness actually installed (the debug variant's
# applicationId may be suffixed); fall back to the literal above.
if adb shell pm list packages in.evorez.vault >/dev/null 2>&1; then
  INSTALLED="$(adb shell pm list packages in.evorez.vault | tr -d '\r' | sed 's/^package://' | grep -v '\.test$' | head -1)"
  [ -n "${INSTALLED}" ] && PKG="${INSTALLED}"
fi
echo "[nimbus] package -> ${PKG}"
OUT="nimbus-artifacts"
LOG="nimbus-visuals.log"
mkdir -p "${OUT}"

echo "[nimbus] starting at $(date -u +%FT%TZ)"

# Keep animations on: the emulator runner's disable-animations is false here,
# but make it explicit in case the image ships with them off.
adb shell settings put global window_animation_scale 1 >/dev/null 2>&1 || true
adb shell settings put global transition_animation_scale 1 >/dev/null 2>&1 || true
adb shell settings put global animator_duration_scale 1 >/dev/null 2>&1 || true

# Clear any screenshots from a previous run (both the app dir and the shared copy).
timeout 30 adb shell "rm -rf /sdcard/Android/data/${PKG}/files/nimbus-shots /sdcard/Download/nimbus-shots" >/dev/null 2>&1 || true
timeout 30 adb shell "mkdir -p /sdcard/Download/nimbus-shots" >/dev/null 2>&1 || true

# 1. Interaction recording: run the driver test with screenrecord in parallel.
echo "[nimbus] recording interaction"
timeout 40 adb shell screenrecord --time-limit 26 --bit-rate 4000000 /sdcard/nimbus-interaction.mp4 >/dev/null 2>&1 &
REC_PID=$!
sleep 2
timeout 300 ./gradlew --no-daemon connectedDebugAndroidTest --stacktrace \
  -Pandroid.testInstrumentationRunnerArguments.class="in.evorez.vault.app.VisualCaptureTest#interactionRecordingDriver" \
  >> "${LOG}" 2>&1 || echo "[nimbus] interaction driver exited non-zero (continuing)"
sleep 3
wait "${REC_PID}" 2>/dev/null || true
timeout 60 adb pull /sdcard/nimbus-interaction.mp4 "${OUT}/nimbus-interaction.mp4" >/dev/null 2>&1 || true
timeout 30 adb shell rm -f /sdcard/nimbus-interaction.mp4 >/dev/null 2>&1 || true

# 2. Screenshots + performance: the rest of VisualCaptureTest and the perf suite.
echo "[nimbus] capturing screenshots and measuring frames"
timeout 900 ./gradlew --no-daemon connectedDebugAndroidTest --stacktrace \
  -Pandroid.testInstrumentationRunnerArguments.class="in.evorez.vault.app.VisualCaptureTest,in.evorez.vault.app.PerformanceMeasurementTest" \
  >> "${LOG}" 2>&1 || echo "[nimbus] capture suite exited non-zero (continuing)"

# 3. Pull the rendered images and the perf report.
#
# The app's external files dir is /storage/emulated/0/Android/data/<pkg>/files;
# `adb shell` runs as the shell user, which cannot list a per-app directory, so
# the files are streamed out with `run-as` (the debug build is debuggable).
mkdir -p "${OUT}/shots"
# The app's external files dir is the absolute path below; `run-as` starts in
# the app's data dir, so both are tried.
timeout 120 adb exec-out "run-as ${PKG} tar -C /storage/emulated/0/Android/data/${PKG}/files/nimbus-shots -cf - ." > "${OUT}/shots.tar" 2>/dev/null || true
if ! tar -tf "${OUT}/shots.tar" >/dev/null 2>&1; then
  timeout 120 adb exec-out "run-as ${PKG} tar -C files/nimbus-shots -cf - ." > "${OUT}/shots.tar" 2>/dev/null || true
fi
if [ -s "${OUT}/shots.tar" ] && tar -tf "${OUT}/shots.tar" >/dev/null 2>&1; then
  tar -xf "${OUT}/shots.tar" -C "${OUT}/shots" 2>/dev/null || true
  echo "[nimbus] streamed screenshots via run-as tar: $(ls "${OUT}/shots" | wc -l) file(s)"
else
  echo "[nimbus] run-as tar produced no archive"
fi
rm -f "${OUT}/shots.tar"
# Primary source: the capture suite also copies every PNG (and nimbus-perf.json)
# into shared storage, which the shell user can always list.
timeout 30 adb shell "ls -la /sdcard/Download/nimbus-shots 2>&1" | head -40 || true
if timeout 30 adb shell ls /sdcard/Download/nimbus-shots >/dev/null 2>&1; then
  timeout 180 adb pull /sdcard/Download/nimbus-shots "${OUT}/shots-shared" >/dev/null 2>&1 || true
  echo "[nimbus] pulled shared screenshots: $(find "${OUT}/shots-shared" -type f 2>/dev/null | wc -l) file(s)"
fi
# Last resort: the app's own external files dir, listed by the app uid.
timeout 60 adb shell "run-as ${PKG} ls -la /storage/emulated/0/Android/data/${PKG}/files/nimbus-shots 2>&1" | head -10 || true
# Fallback: some images were copied by the assertion shard's adb pull path.
for dir in "/sdcard/Android/data/${PKG}/files/nimbus-shots" "/storage/emulated/0/Android/data/${PKG}/files/nimbus-shots"; do
  if timeout 30 adb shell ls "$dir" >/dev/null 2>&1; then
    timeout 120 adb pull "$dir" "${OUT}/shots-fallback" >/dev/null 2>&1 || true
    break
  fi
done

# Flatten whatever was pulled into nimbus-artifacts/ for a predictable artifact.
for sub in shots shots-shared shots-fallback; do
  if [ -d "${OUT}/${sub}" ]; then
    find "${OUT}/${sub}" -type f \( -name '*.png' -o -name '*.json' \) -exec mv -f {} "${OUT}/" \; 2>/dev/null || true
    rm -rf "${OUT}/${sub}"
  fi
done

timeout 30 adb shell "ls -la /sdcard/Download/nimbus-shots 2>&1" || true
ls -la "${OUT}" | sed -n '1,80p'
echo "[nimbus] PNG files: $(find "${OUT}" -name '*.png' | wc -l)"
echo "[nimbus] MP4 files: $(find "${OUT}" -name '*.mp4' | wc -l)"
[ -f "${OUT}/nimbus-perf.json" ] && cat "${OUT}/nimbus-perf.json" || echo "[nimbus] no perf report found"
# A visuals run that collected nothing is a failure, not a quiet success.
PNG_COUNT=$(find "${OUT}" -name '*.png' | wc -l)
if [ "${PNG_COUNT}" -eq 0 ]; then
  echo "::error title=nimbus-visuals::no screenshots were collected (adb=${ADB}, see ${LOG})"
  exit 1
fi
exit 0
