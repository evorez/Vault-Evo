# Evorez Vault — Implementation status (Agent 2)

Legend: ✅ done + verified · 🟡 implemented, verification pending · 🔧 known defect ·
⬜ not implemented · ⛔ external blocker · 📱 needs a real device

## Product functionality

| Area | Status | Notes |
|---|---|---|
| Vault creation, unlock, lock, auto-lock | ✅ | host-tested state machine + on-device UI |
| Password manager (create/edit/delete/favourite, generator) | ✅ | single-vault CRUD, generator, history |
| Encrypted notes (kinds, pin, version history, formatting) | ✅ | editor in Notes tab |
| Developer vault (projects, secrets, recovery notes) | 🟡 | no signing-profile certificate inspection yet |
| Authenticator (TOTP/HOTP/Steam, otpauth, live codes) | ✅ | RFC vectors green |
| Backup Doctor (5 stages, restore simulation) | ✅ | host-tested end-to-end |
| Encrypted backup export + restore into new vault | ✅ | in-app flow + tests |
| Import (Chrome/Bitwarden/KeePass/1Password CSV, Aegis, JSON) | ✅ | preview + selective apply |
| Password health (weak/reused/expired/old) | ✅ | offline only |
| Multiple vaults | 🟡 | multiple files supported; UI lists them on lock screen |
| AutofillService / Credential Manager / passkeys | ⬜ | requires platform APIs; see below |
| Google Drive encrypted backup | ⬜ | needs OAuth + INTERNET permission; deliberately absent |
| Breach checks (k-anonymity) | ⬜ | optional, off by default |
| Biometric unlock UI | 🟡 | Keystore envelope present; no BiometricPrompt UI yet |
| QR scanner for otpauth | ⬜ | needs camera permission; manual entry + otpauth parsing work |

## Engineering infrastructure

* `scripts/setup-toolchain.sh` — bootstraps JDK/Kotlin/aapt2/d8/apksigner/android.jar
* `scripts/test-core.sh` — 153 host assertions
* `scripts/build-apk.sh` — signed debug APK without Gradle
* `gradlew`/CI workflow — ⛔ blocked: no Gradle distribution reachable

## Known gaps before release

1. AutofillService and Credential Manager require the AndroidX/Play services
   libraries, which cannot be resolved in this sandbox.
2. QR scanning and biometric prompt UI are not wired yet.
3. Google Drive backup needs an OAuth client and network permission.
4. Certificate metadata inspection of attached keystores is not implemented.

## Device verification checklist

* Install `artifacts/evorez-vault-agent2-debug.apk` on Android 8+.
* Create vault → add login → add note → lock → kill app → unlock → verify data.
* Export backup → restore into a new vault → compare items.
* Confirm screenshot/recents are blocked (`FLAG_SECURE`).
