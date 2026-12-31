# Evorez Vault — Implementation status (Agent 2)

Legend: ✅ done + verified · 🟡 implemented, verification pending · 🔧 known defect ·
⬜ not implemented · ⛔ external blocker · 📱 needs a real device

## Product functionality

| Area | Status | Notes |
|---|---|---|
| Vault creation, unlock, lock, auto-lock | ✅ | host-tested state machine + on-device UI |
| Change master passphrase / re-key (+ new key file) | ✅📱 | fresh salt, old keys invalidated, biometric envelope dropped; UI in Settings |
| Password manager (create/edit/delete/favourite, generator) | ✅ | single-vault CRUD, generator, history |
| Encrypted notes (kinds, pin, version history, formatting, notebooks) | ✅ | editor in Notes tab, notebook chip filter |
| Developer vault (projects, secrets, recovery notes, keystore/cert inspection) | ✅ | PEM/DER/PKCS#12/JKS metadata, fingerprints, expiry |
| Authenticator (TOTP/HOTP/Steam, otpauth, live codes) | ✅ | RFC vectors green |
| Authenticator QR: camera scan, image import, manual entry | ✅📱 | camera opened only on explicit tap; permission requested at point of use; decoder validated against reference images |
| Authenticator organisation (groups) | ✅ | create/remove groups, move entries |
| Authenticator QR display (move to another device) | ✅ | explicit "Show QR" confirmation before the secret is shown |
| Encrypted authenticator export | ✅ | container sealed with a user passphrase (VaultCodec.sealWithPayload) |
| Backup Doctor (5 stages, restore simulation) | ✅ | host-tested end-to-end |
| Encrypted backup export + restore into new vault | ✅ | in-app flow + tests |
| Import (Chrome/Bitwarden/KeePass/1Password CSV, Aegis, JSON) | ✅ | preview + selective apply |
| Password health (weak/reused/expired/old) | ✅ | offline only |
| Multiple vaults | 🟡 | multiple files supported; UI lists them on lock screen |
| Bulk operations (select, move, fav, pin, archive, trash, tag, duplicate, delete) | ✅ | Vault tab "Select / bulk" |
| KDBX 4 read-only import | ⛔ | needs Argon2 + Twofish + ChaCha20; no vetted impl reachable, see FORMAT.md |
| AutofillService | 🟡📱 | framework-only service, session-gated, origin-matched; needs on-device verification |
| Credential Manager / Digital Asset Links passkeys | ⬜ | needs Play services `androidx.credentials`; not resolvable here. Passkey items are stored in the model for future wiring |
| Google Drive encrypted backup | ⬜ | needs OAuth + INTERNET permission; deliberately absent |
| Breach checks (k-anonymity) | ⬜ | optional, off by default |
| Biometric unlock UI | 🟡📱 | Security toggle + lock-screen prompt wired via auth-required Keystore key; host-tested envelope codec; device verification pending |
| QR scanner for otpauth | ✅📱 | pure-Kotlin QrDecoder + camera preview; no third-party scanner library; needs on-device verification |

## Engineering infrastructure

* `scripts/setup-toolchain.sh` — bootstraps JDK/Kotlin/aapt2/d8/apksigner/android.jar
* `scripts/test-core.sh` — 260 host assertions
* `scripts/build-apk.sh` — signed debug APK without Gradle
* `gradlew` + `.github/workflows/android.yml` — ✅ green on GitHub Actions (run 52842361580, `:core:test :app:assembleDebug`)

## Known gaps before release

1. Credential Manager / passkey provider requires AndroidX + Play services
   libraries, which cannot be resolved in this sandbox.
2. Biometric unlock and the QR camera path need on-device verification (they cannot be exercised in the sandbox).
3. Google Drive backup needs an OAuth client and network permission.

## Device verification checklist

* Install `artifacts/evorez-vault-agent2-debug.apk` on Android 8+.
* Create vault → add login → add note → lock → kill app → unlock → verify data.
* Export backup → restore into a new vault → compare items.
* Confirm screenshot/recents are blocked (`FLAG_SECURE`).
