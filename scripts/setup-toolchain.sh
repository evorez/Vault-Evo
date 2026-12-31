#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# Vault Evo — sandbox toolchain bootstrap.
#
# The build/CI sandbox for this project has no Android SDK and no access to
# Google Maven.  This script assembles a minimal, real Android build toolchain
# from sources that *are* reachable (PyPI, npm, GitHub) so that a signed debug
# APK can still be produced and the JVM-testable security core can be verified.
#
# Everything is installed under $VAULT_TOOLCHAIN (default ~/.vault-toolchain),
# i.e. outside the repository, so no binaries are ever committed.
#
#   ./scripts/setup-toolchain.sh
#
# Requirements: python3, pip/venv, git, curl, unzip, zip.
# ---------------------------------------------------------------------------
set -euo pipefail

TC="${VAULT_TOOLCHAIN:-$HOME/.vault-toolchain}"
ANDROID_JAR_VERSION="${ANDROID_JAR_VERSION:-android-34}"
AAPT_PACKAGE="${AAPT_PACKAGE:-aaptjs3@2.0.2}"
KOTLIN_PACKAGE="${KOTLIN_PACKAGE:-kotlin-compiler@2.5.0}"
BUILD_TOOLS_LIB="${BUILD_TOOLS_LIB:-Android/build-tools/36.1.0/lib}"

log() { printf '\033[1;36m[toolchain]\033[0m %s\n' "$*"; }
die() { printf '\033[1;31m[toolchain] %s\033[0m\n' "$*" >&2; exit 1; }

command -v python3 >/dev/null || die "python3 is required"
command -v git    >/dev/null || die "git is required"
command -v curl   >/dev/null || die "curl is required"
command -v unzip  >/dev/null || die "unzip is required"

mkdir -p "$TC"
cd "$TC"

# --- 1. JDK (Temurin 21, shipped as a PyPI wheel) --------------------------
if [ !x"$($TC/jdk/bin/java -version 2>&1 | head -1)" != x"" ] && "$TC/jdk/bin/java" -version >/dev/null 2>&1; then
    log "JDK already present at $TC/jdk"
else
    log "Installing JDK 21 via PyPI (jdk4py)…"
    python3 -m venv "$TC/venv"
    "$TC/venv/bin/pip" install -q --disable-pip-version-check 'jdk4py==21.0.13.1'
    ln -sfn "$TC/venv/lib/python3.11/site-packages/jdk4py/java-runtime" "$TC/jdk"
    "$TC/jdk/bin/java" -version
fi

# --- 2. Kotlin compiler (npm ships the full compiler) ----------------------
if [ ! -x "$TC/kotlin-compiler/bin/kotlinc" ]; then
    log "Installing Kotlin compiler ${KOTLIN_PACKAGE}…"
    tmp="$(mktemp -d)"
    curl -fsSL -o "$tmp/kotlin.tgz" "https://registry.npmjs.org/kotlin-compiler/-/kotlin-compiler-2.5.0.tgz"
    tar xzf "$tmp/kotlin.tgz" -C "$tmp"
    mv "$tmp/package" "$TC/kotlin-compiler"
    rm -rf "$tmp"
fi
export JAVA_HOME="$TC/jdk"
export PATH="$JAVA_HOME/bin:$PATH"
"$TC/kotlin-compiler/bin/kotlinc" -version

# --- 3. aapt2 (npm ships prebuilt Linux/macOS/Windows binaries) ------------
if [ ! -x "$TC/aapt2" ]; then
    log "Installing aapt2 (${AAPT_PACKAGE})…"
    tmp="$(mktemp -d)"
    curl -fsSL -o "$tmp/aapt.tgz" "https://registry.npmjs.org/aaptjs3/-/aaptjs3-2.0.2.tgz"
    tar xzf "$tmp/aapt.tgz" -C "$tmp"
    rm -rf "$TC/aaptjs3"
    mkdir -p "$TC/aaptjs3"
    cp -r "$tmp/package/." "$TC/aaptjs3/"
    chmod +x "$TC/aaptjs3/bin/x64/linux/aapt2"
    ln -sfn "$TC/aaptjs3/bin/x64/linux/aapt2" "$TC/aapt2"
    rm -rf "$tmp"
fi
"$TC/aapt2" version

# --- 4. d8 + apksigner (build-tools jars, platform independent) -----------
if [ ! -f "$TC/d8.jar" ] || [ ! -f "$TC/apksigner.jar" ]; then
    log "Fetching d8/apksigner from the PlatformSDKs mirror…"
    tmp="$(mktemp -d)"
    git clone --depth 1 --filter=blob:none --sparse --no-checkout \
        https://github.com/MagicFoundation/PlatformSDKs.git "$tmp/psdk" >/dev/null 2>&1
    ( cd "$tmp/psdk" \
        && git sparse-checkout set "$BUILD_TOOLS_LIB" >/dev/null 2>&1 \
        && git checkout >/dev/null 2>&1 )
    cp "$tmp/psdk/$BUILD_TOOLS_LIB/d8.jar"      "$TC/d8.jar"
    mkdir -p "$TC/apktool-node/lib"
    cp "$tmp/psdk/$BUILD_TOOLS_LIB/apksigner.jar" "$TC/apktool-node/lib/apksigner.jar"
    ln -sfn "$TC/apktool-node/lib/apksigner.jar" "$TC/apksigner.jar"
    rm -rf "$tmp"
fi

# --- 5. android.jar (compile-time platform stubs) --------------------------
if [ ! -f "$TC/android.jar" ]; then
    log "Fetching ${ANDROID_JAR_VERSION}/android.jar…"
    tmp="$(mktemp -d)"
    git clone --depth 1 --filter=blob:none --sparse --no-checkout \
        https://github.com/Reginer/aosp-android-jar.git "$tmp/aosp" >/dev/null 2>&1
    ( cd "$tmp/aosp" \
        && git sparse-checkout set "$ANDROID_JAR_VERSION" >/dev/null 2>&1 \
        && git checkout >/dev/null 2>&1 )
    cp "$tmp/aosp/$ANDROID_JAR_VERSION/android.jar" "$TC/android.jar"
    rm -rf "$tmp"
fi

log "Toolchain ready in $TC"
cat <<EOF
  java      : $TC/jdk/bin/java
  kotlinc   : $TC/kotlin-compiler/bin/kotlinc
  aapt2     : $TC/aapt2
  d8        : $TC/d8.jar
  apksigner : $TC/apksigner.jar
  android   : $TC/android.jar
EOF
