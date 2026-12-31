#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# build-apk.sh — produces a signed debug APK without Gradle or Google Maven.
#
#   ./scripts/build-apk.sh [output.apk]
#
# Pipeline (all steps verified to work in this sandbox):
#   kotlinc  core + app sources  ->  .class
#   zip                          ->  classes.jar
#   d8       classes.jar + stdlib->  classes.dex
#   aapt2    link resources      ->  base.apk
#   zip      add classes.dex     ->  unsigned apk
#   apksigner debug keystore     ->  signed APK
#
# The Gradle files remain the source of truth for a normal checkout; this
# script exists so the app can be built and verified where Gradle cannot run.
# ---------------------------------------------------------------------------
set -euo pipefail

TC="${VAULT_TOOLCHAIN:-$HOME/.vault-toolchain}"
if [ ! -x "$TC/jdk/bin/java" ] || [ ! -x "$TC/kotlin-compiler/bin/kotlinc" ]; then
    echo "[build-apk] toolchain missing — run scripts/setup-toolchain.sh first" >&2
    exit 1
fi
export JAVA_HOME="$TC/jdk"
export PATH="$JAVA_HOME/bin:$PATH"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="${1:-$ROOT/artifacts/evorez-vault-agent2-debug.apk}"
BUILD="$ROOT/build/apk"
rm -rf "$BUILD"
mkdir -p "$BUILD/obj" "$BUILD/dex" "$(dirname "$OUT")"

KOTLINC="$TC/kotlin-compiler/bin/kotlinc"
STDLIB="$TC/kotlin-compiler/lib/kotlin-stdlib.jar"
ANDROID_JAR="$TC/android.jar"
AAPT2="$TC/aapt2"
D8="$TC/d8.jar"
APKSIGNER="$TC/apksigner.jar"

echo "[1/7] collecting sources"
# The sandbox build has no Maven access, so it compiles the builtin QR engine
# (src/builtin) instead of the ZXing-backed one (src/zxing).
find "$ROOT/core/src/main/kotlin" "$ROOT/core/src/builtin/kotlin" "$ROOT/app/src/main/kotlin" "$ROOT/app/src/builtin/kotlin" -name '*.kt' | sort > "$BUILD/srcs.txt"
echo "      $(wc -l < "$BUILD/srcs.txt") Kotlin files"

echo "[2/7] compiling with kotlinc"
"$KOTLINC" @"$BUILD/srcs.txt" \
    -classpath "$ANDROID_JAR" \
    -d "$BUILD/obj" \
    -nowarn 2>&1 | grep -v "^warning:" | grep -v "^ *\^" | grep -v "^ \{8\}" || true
if [ ! -d "$BUILD/obj/in/evorez" ]; then
    echo "[build-apk] compilation produced no classes" >&2
    exit 1
fi

echo "[3/7] packaging classes.jar"
( cd "$BUILD/obj" && zip -qr "$BUILD/classes.jar" . )

echo "[4/7] dexing with d8"
java -cp "$D8" com.android.tools.r8.D8 \
    --release \
    --lib "$ANDROID_JAR" \
    --min-api 26 \
    --output "$BUILD/dex" \
    "$BUILD/classes.jar" \
    "$STDLIB" >/dev/null 2>&1 || true
if [ ! -f "$BUILD/dex/classes.dex" ]; then
    echo "[build-apk] d8 produced no classes.dex" >&2
    exit 1
fi

echo "[5/7] linking resources with aapt2"
# AGP 8 takes the package from `namespace`, but aapt2 needs a `package`
# attribute in the manifest itself.  Inject it into a temporary copy so the
# committed manifest stays AGP-canonical.
python3 - "$ROOT/app/src/main/AndroidManifest.xml" "$BUILD/AndroidManifest.xml" <<'PYEOF'
import re, sys
src, dst = sys.argv[1], sys.argv[2]
text = open(src).read()
if 'package=' not in text.split('>')[0]:
    text = text.replace(
        '<manifest xmlns:android="http://schemas.android.com/apk/res/android">',
        '<manifest xmlns:android="http://schemas.android.com/apk/res/android"\n    package="in.evorez.vault.agent2">',
        1,
    )
# The sandbox build compiles src/builtin, not src/credentials, so it does not
# include the AndroidX Credential Manager provider classes. Strip their manifest
# blocks so the APK does not advertise a provider that is not compiled in.
text = re.sub(r'\s*<!--\s*Android Credential Manager provider.*?-->', '', text, flags=re.S)
text = re.sub(r'\s*<service\s+android:name="in\.evorez\.vault\.app\.credentials\.EvorezCredentialProviderService".*?</service>', '', text, flags=re.S)
text = re.sub(r'\s*<activity\s+android:name="in\.evorez\.vault\.app\.credentials\.CredentialResultActivity".*?/>', '', text, flags=re.S)
text = re.sub(r'\s*<activity\s+android:name="in\.evorez\.vault\.app\.credentials\.CredentialUnlockActivity".*?/>', '', text, flags=re.S)
open(dst, 'w').write(text)
PYEOF

"$AAPT2" compile --dir "$ROOT/app/src/main/res" -o "$BUILD/res.zip" >/dev/null
"$AAPT2" link \
    -o "$BUILD/base.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$BUILD/AndroidManifest.xml" \
    --min-sdk-version 26 \
    --target-sdk-version 35 \
    --version-code 1 \
    --version-name 1.0.0 \
    --java "$BUILD/gen" \
    "$BUILD/res.zip" >/dev/null

echo "[6/7] adding classes.dex"
cp "$BUILD/base.apk" "$BUILD/unsigned.apk"
( cd "$BUILD/dex" && zip -q -j "$BUILD/unsigned.apk" classes.dex )

echo "[7/7] signing with the debug keystore"
KEYSTORE="$BUILD/debug.keystore"
"$JAVA_HOME/bin/keytool" -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass android -keypass android \
    -alias evorez-debug -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Evorez Vault Debug,O=Evorez Labs,C=IN" >/dev/null 2>&1
java -jar "$APKSIGNER" sign \
    --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
    --out "$OUT" "$BUILD/unsigned.apk"
java -jar "$APKSIGNER" verify --print-certs "$OUT" | head -4
"$AAPT2" dump badging "$OUT" | grep -E "^(package|launchable-activity|sdkVersion|targetSdkVersion|uses-permission)" || true
ls -lh "$OUT"
echo "[build-apk] done -> $OUT"
