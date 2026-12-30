# Evorez Vault — Agent 2 implementation

An independent, offline-first, native Android personal vault built by **Agent 2**
for Evorez Labs. Five products in one encrypted container: password manager,
encrypted notes, developer vault, authenticator, and Backup Doctor.

* Brand: **Evorez Vault** (development name Vault Evo)
* Production app id: `in.evorez.vault`
* **This build's app id: `in.evorez.vault.agent2`** (kept distinct so it can sit
  beside the other engineer's build on one device without sharing data)
* Version: `1.0.0` (versionCode 1)
* Zero permissions. No account, no subscription, no ads, no analytics, no
  telemetry, no backend. Nothing in this app opens a socket.

## Repository layout

```
core/       pure Kotlin/JVM security core (no Android dependency)
  crypto/   SHA-256, HMAC, PBKDF2-HMAC-SHA-256, AES-256-GCM, key derivation, key files
  format/   EVRX v1 container: authenticated header + AES-256-GCM payload
  model/    vault domain model + JSON serialiser
  auth/     HOTP / TOTP / Steam one-time passwords, otpauth URIs
  gen/      password / passphrase / PIN / username generator + entropy scoring
  io/       RFC 4180 CSV, multi-format import & export
  backup/   Backup Doctor: five-stage verification + restore simulation
  audit/    local activity log (credential-scrubbed), password health report
  session/  auto-lock state machine, clipboard guard, recovery-code kit
app/        Android layer (one Activity, framework views, Keystore)
scripts/    setup-toolchain.sh, test-core.sh, build-apk.sh
docs/       ARCHITECTURE.md, SECURITY.md, ROADMAP.md, LICENSES.md
artifacts/  signed debug APK output (git-ignored)
```

## Build and test (no Gradle needed)

The build environment used for this work has no Android SDK and cannot reach
Google Maven, so Gradle cannot run. The same sources build through a small,
verified pipeline instead:

```bash
./scripts/setup-toolchain.sh   # JDK, Kotlin, aapt2, d8, apksigner, android.jar
./scripts/test-core.sh         # 153 host-side assertions (RFC/NIST vectors, tamper tests)
./scripts/build-apk.sh         # -> artifacts/evorez-vault-agent2-debug.apk
```

In a normal checkout with Android Studio / a Maven mirror, `./gradlew
assembleDebug` uses the same sources (`:core` is a plain `kotlin("jvm")`
module and `app` is a standard Android module).

### Installing on a phone

Copy `artifacts/evorez-vault-agent2-debug.apk` to the device and open it (allow
"install unknown apps" for the file manager), or:

```bash
adb install -r artifacts/evorez-vault-agent2-debug.apk
```

## First-run acceptance flow

1. Launch → *Create your vault* → name + passphrase (8+ chars) → **Create vault**.
2. Home → **+** → *Login* → fill fields → **Save login**.
3. Home → **+** → *Note* → write → **Save note**.
4. Home → **Lock**, then swipe the app away and reopen.
5. Enter the passphrase → **Unlock** → both items are listed.
6. Home → **Backup** → set a backup passphrase → **Create backup**. Backup
   Doctor verifies all five stages before the file is written.
7. Settings → **Create another vault** (or *I already have a .evorez backup* on
   the onboarding screen) → restore the backup → verify the items appear.

## What this build does not include

See `docs/ROADMAP.md` for the full status table. Headline gaps: AutofillService
/ Credential Manager / passkey provider (needs AndroidX + Play services
libraries that cannot be resolved here), QR camera scanning, biometric prompt
UI is wired but not surfaced in the lock screen yet, Google Drive backup
(intentionally absent so the manifest stays permission-free), and signing
certificate inspection for attached keystores.

## Honest limitations

* Host tests verify the cryptography and data logic on a JVM; they do **not**
  prove behaviour on a device.
* Device verification of the acceptance flow above is still required.
* This is an independent implementation; it shares no code with the other
  engineer's build.
