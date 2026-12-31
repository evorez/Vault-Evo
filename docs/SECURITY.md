# Evorez Vault — Security Model

## What protects user data

| Layer | Mechanism |
|---|---|
| Master secret | User passphrase (+ optional key file), never stored |
| Key derivation | PBKDF2-HMAC-SHA-256, 600 000 iterations, 32-byte random salt |
| Confidentiality | AES-256-GCM (platform provider) |
| Integrity | GCM tag + header HMAC-SHA-256 + payload SHA-256 |
| Header authenticity | MAC key derived from the passphrase |
| Device layer | Android Keystore (hardware-backed where available) for non-secret preferences and the optional biometric unlock envelope |
| Screen capture | `FLAG_SECURE` on the Activity |
| Clipboard | Secrets copied to clipboard are cleared after 30 s |
| Autofill | Framework `AutofillService`; session-gated, origin-matched, never logs or stores secrets |
| Backups | `allowBackup=false` + full `data-extraction-rules` exclusion |
| Audit log | Encrypted inside the vault container, credential-scrubbed |

## Biometric unlock

Opt-in convenience feature. After a normal passphrase unlock the user may enable
it for that vault; the app then stores the vault's *already-derived* session keys
(salt, iteration count, key-file flag, enc key, mac key) wrapped with an
AES-256-GCM Android Keystore key created with `setUserAuthenticationRequired(true)`
and per-use authentication. The wrapped blob lives in app-private preferences,
is bound to the vault id via GCM AAD, and is only unwrapped after the system
`BiometricPrompt` succeeds with a `CryptoObject`.

Properties that matter:

* The master passphrase is **never** stored, in any form. The vault container
  format and PBKDF2 derivation are unchanged.
* The envelope is a cache, not an authority: the released keys are handed to the
  normal container open path, which re-checks the header HMAC, GCM tag and
  payload hash. A stale envelope (e.g. after a passphrase change) fails closed
  and the app drops it and asks for the passphrase.
* Deleting the envelope, a Keystore reset or a change of biometric enrolment
  costs convenience only — the passphrase still opens the `.evorez` file.
* Disabling biometric unlock removes the wrapped blob and deletes the Keystore
  key entry.

Residual risk: the envelope means a device-local attacker who can satisfy the
platform biometric check on an unlocked device can unlock the vault without the
passphrase — exactly the trade-off the user opts into, comparable to every
mainstream password manager. The Security tab shows the state and lets the user
turn it off at any time.

## Autofill exposure rules

The included `EvorezAutofillService` is deliberately conservative:

* It answers a fill request only while **all** of these hold: the in-app autofill
  switch is on, the app's session signal (a time-bounded flag, cleared on manual
  lock, auto-lock and backgrounding) says the vault is unlocked, and the app
  process actually holds the decrypted vault in memory. The service never
  derives a key and never sees the passphrase. If the process is gone, or the
  vault was locked, the response is empty and the user opens the app.
* A login is offered only when the requesting app's package name matches the
  login's stored package, or the requesting web domain matches one of the
  login's URLs (normalised; sub-domains match, look-alike suffixes do not). No
  origin, no match, no offer.
* Passwords are delivered through `AutofillValue` datasets straight to the
  target field; they are never logged or written anywhere.
* Saving credentials typed into other apps is **not** implemented — the app's
  own editor is the only write path, so no third-party credential is captured.

These rules live in `core/autofill/AutofillPolicy.kt` and are covered by host
tests, including look-alike-domain rejection.

## Autofill trust model (Phase 1)

Autofill is opt-in and only offers a suggestion when **all** of the following
hold; every other case is refused with a diagnostic reason and nothing is shown.

1. Autofill is enabled and the in-process session is unlocked and fresh.
2. If strict mode is on, the device key is hardware-backed.
3. The request names exactly **one** web origin. A structure that carries more
   than one distinct `webDomain` is refused (`AMBIGUOUS_ORIGIN`) — we never
   guess which origin the user meant.
4. **Web path:** the requesting package is a verified browser — either the
   current `ROLE_BROWSER` holder via `RoleManager`, or a package for which the
   OS reports a Digital Asset Link for the domain (`domainVerifiedForPackage`).
   The domain must have a registrable suffix per the bundled Public Suffix List
   (offline, `docs/LICENSES.md`). The saved credential's host is matched
   **one-directionally**: a bare domain covers its sub-domains; a saved
   sub-domain never leaks upward; `www.` is treated as equivalent.
5. **App path:** the caller's signing certificate set is read live via
   `PackageManager` and must be non-empty (no certificates ⇒ refuse). It must
   **exactly equal** the certificate set recorded in the login's `AppBinding`
   for that package. A bare package name is never trusted; a re-signed or
   side-loaded look-alike package fails the equality check.

Package visibility is granted with a permission-free `<queries>` block for
launcher apps and https browsers (autofill is not on Android's automatic
visibility list, so without it `getPackageInfo` throws). `QUERY_ALL_PACKAGES`
is deliberately not requested.

Digital Asset Links verification is performed **offline** against the OS's own
verification status and a user-pinned certificate set for the chosen browser;
no network request is made and no network permission is declared.

### Session lifecycle hardening

* The auto-lock timeout is enforced by a ticker **and** re-checked in
  `onResume`, because the ticker does not run while the app is stopped or the
  device sleeps.
* A hard ceiling (`maxSessionMillis`, default 12 h) ends an unlocked session
  regardless of activity, so a continuously-touched screen cannot keep the vault
  open forever.
* Launching a system picker (document/certificate) suspends only the
  lock-on-background rule for the duration of the picker, so the picked result
  is not delivered to a locked screen; the idle timeout and absolute expiry
  still apply, and a picker result never resurrects a locked session.
* Re-keying without a key file removes any stale key file, and every lock path
  wipes plaintext picker buffers from process memory (imported CSV, pending
  attachment, pending certificate, restore buffer) in addition to wiping keys.
* The audit log is persisted with the vault and replayed into the session on
  unlock, so the activity history survives a lock.

## Authenticator (Phase 2)

* **Camera permission** is the only permission in the manifest and is
  authorised for one purpose: scanning an otpauth QR code after an explicit tap
  on "Start camera". It is requested at the moment of first use, the preview is
  opened only after that tap, and it is closed on every exit path (navigation
  away from the screen and `onStop`).
* **QR decoding is done on-device.** In the Gradle/CI build the maintained ZXing
  core decoder is preferred (`app/qr/QrDecoderBridge.kt`); the sandbox build
  uses the pure-Kotlin decoder (`core/qr/QrDecoder.kt`):
  Otsu binarisation, finder-pattern detection, affine sampling, format/version
  BCH correction and Reed–Solomon error correction. No scanner library is
  linked in and no image or decoded content leaves the device.
* **A scanned otpauth URI is never added automatically.** It is shown on a
  confirmation screen with its issuer, type, digits, period and algorithm; only
  an explicit "Add this entry" stores it.
* **OTP QR display** (`Show QR`) is behind an explicit confirmation because the
  QR contains the secret.
* **Authenticator export** is encrypted with a passphrase the user chooses,
  using the same `.evrx` container construction as the vault
  (`VaultCodec.sealWithPayload`); the plaintext document never touches disk
  unencrypted.
* **HOTP counters advance** after a code is copied, so a used code is not
  offered again.

## Explicit non-goals / limitations

* No custom cryptographic algorithm is invented; every primitive is a published
  standard from the platform provider.
* The Agent 2 build has **no network permission** and no Google Drive client, so
  the optional Drive backup is not present.
* KDBX (KeePass 2.x) import/export is implemented through the maintained
  **Kotpass** library (`app.keemobile:kotpass`, MIT) in the Gradle/CI build.
  All KDBX cryptography (Argon2, AES/ChaCha20, Salsa20) is Kotpass's; nothing is
  hand-rolled and EVRX remains the on-disk format. The restricted sandbox build
  ships a stub that reports KDBX unavailable rather than a partial implementation.
  CSV/JSON import still covers KeePass 1.x / KeePassXC CSV exports.
* No hidden password reset exists. A lost passphrase means unrecoverable data —
  this is a deliberate property, documented in the onboarding copy.
* Passphrase strength is the user's responsibility; the app enforces a minimum
  length and warns, but cannot enforce entropy.

## Threat model notes

* An attacker with the encrypted `.evorez` file and the device cannot decrypt it
  without the passphrase (and key file, if used).
* An attacker with root on an unlocked device can read decrypted memory; no
  mobile vault defends against a live privileged attacker.
* Backup files are only as safe as their passphrase and storage location.

## Verification

All cryptographic claims above are covered by host-side tests (`scripts/test-core.sh`)
using RFC 4226 / RFC 6238 / RFC 4231 / FIPS 180-4 / NIST GCM vectors, plus
tamper, truncation, wrong-passphrase and key-file tests. Host tests do **not**
prove Android runtime behaviour; device verification is tracked separately.
