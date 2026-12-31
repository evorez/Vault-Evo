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
* Master-passphrase re-key (fresh salt, new content key, optional new key file),
  framework-only AutofillService, biometric convenience unlock, developer keystore
  inspection, Backup Doctor, import/export — see `docs/ROADMAP.md`.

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
  cert/     PEM / DER / PKCS#12 / JKS inspection (fingerprints, expiry)
  ops/      folder & notebook trees, bulk move/favourite/archive/trash/tag
  session/  + BiometricEnvelope: vault-bound codec for the wrapped unlock keys
  autofill/ AutofillPolicy: when a login may be offered to the system autofiller
app/        Android layer (one Activity, framework views, Keystore)
scripts/    setup-toolchain.sh, test-core.sh, build-apk.sh
docs/       ARCHITECTURE.md, SECURITY.md, ROADMAP.md, LICENSES.md
artifacts/  signed debug APK output (git-ignored)
```

## Build and test (no Gradle needed)

The canonical build is Gradle (`./gradlew :core:test :app:assembleDebug`), run on
GitHub Actions (`.github/workflows/android.yml`) and green on this branch. The
sandbox that produced the commits has no Android SDK and cannot reach Google
Maven, so the same sources can also be built through a small, verified
pipeline:

```bash
./scripts/setup-toolchain.sh   # JDK, Kotlin, aapt2, d8, apksigner, android.jar
./scripts/test-core.sh         # 193 host-side assertions (RFC/NIST vectors, tamper tests)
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

See `docs/ROADMAP.md` for the full status table. Headline gap: Google Drive
backup (intentionally absent to avoid an INTERNET permission).

A genuine Android **Credential Manager provider** is included (Phase 3B): a
`CredentialProviderService` over the official `androidx.credentials` library
that stores passkeys and passwords in the encrypted vault, with origin gating,
a locked-vault unlock flow, biometric/device-credential user verification,
account selection and credential management/deletion in the app. It compiles in
the Gradle/CI build (`app/src/credentials`); the sandbox build strips the
provider from its manifest because it cannot resolve AndroidX. On-device
verification of the provider flow is still required.

Biometric convenience unlock **is** wired: enable it from Security after a
passphrase unlock, and the lock screen offers *Unlock with biometrics*. The
derived session keys are wrapped by an auth-required Android Keystore key; the
passphrase is never stored. See `docs/SECURITY.md`.

A framework-only **AutofillService** is included (no AndroidX, no Play services,
no extra permissions): after selecting *Evorez Vault* in Android's autofill
settings, matching logins are offered in other apps/browsers only while the vault
is unlocked in the app. The in-app switch is in the Security tab.

The authenticator supports TOTP/HOTP/Steam, QR scanning from the camera
(permission requested at point of use), QR import from a picked image, manual
entry, groups, an explicit "Show QR" to move an entry to another device, and an
encrypted export. CAMERA is the only permission in the manifest and is used
solely for the user-initiated QR scan.

Developer-vault keystores *are* inspected now: PEM/DER/PKCS#12/JKS metadata
(CN, issuer, validity, SHA-256/SHA-1 fingerprints) is parsed in `core/cert` and
shown in the dev-project detail screen. KDBX (KeePass 2.x) import **and** export
now ship through the maintained **Kotpass** library (`app.keemobile:kotpass`,
MIT, Maven Central): the Gradle/CI build compiles the real engine in
`core/src/kdbx`, while the restricted sandbox build compiles a stub that reports
KDBX unavailable. EVRX remains the on-disk format — KDBX is an interoperability
layer, not a second storage format, and no KDBX cryptography is hand-written.

## Honest limitations

* Host tests verify the cryptography and data logic on a JVM; they do **not**
  prove behaviour on a device.
* Device verification of the acceptance flow above is still required.
* This is an independent implementation; it shares no code with the other
  engineer's build.
