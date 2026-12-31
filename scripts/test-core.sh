#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# Compiles the :core module and runs the host-side JVM test suite.
#
#   ./scripts/test-core.sh
#
# This is the primary verification path inside the restricted sandbox: it needs
# no Android SDK and no network access to Google Maven.
# ---------------------------------------------------------------------------
set -euo pipefail

TC="${VAULT_TOOLCHAIN:-$HOME/.vault-toolchain}"
if [ ! -x "$TC/jdk/bin/java" ] || [ ! -x "$TC/kotlin-compiler/bin/kotlinc" ]; then
    echo "Toolchain missing — running scripts/setup-toolchain.sh first." >&2
    "$PWD/scripts/setup-toolchain.sh"
fi

export JAVA_HOME="$TC/jdk"
export PATH="$JAVA_HOME/bin:$PATH"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD="$(mktemp -d)"
trap 'rm -rf "$BUILD"' EXIT

echo "[test-core] compiling :core main + test sources"
find "$ROOT/core/src/main/kotlin" "$ROOT/core/src/builtin/kotlin" "$ROOT/core/src/test/kotlin" -name '*.kt' ! -name 'SelfCheckTest.kt' > "$BUILD/srcs.txt"
"$TC/kotlin-compiler/bin/kotlinc" @"$BUILD/srcs.txt" -d "$BUILD/classes"

echo "[test-core] running host-side suite"
"$JAVA_HOME/bin/java" -cp "$BUILD/classes:$ROOT/core/src/main/resources:$ROOT/core/src/test/resources:$TC/kotlin-compiler/lib/kotlin-stdlib.jar" \
    'in.evorez.vault.core.test.AllTests'
