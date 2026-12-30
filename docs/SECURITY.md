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

## Explicit non-goals / limitations

* No custom cryptographic algorithm is invented; every primitive is a published
  standard from the platform provider.
* The Agent 2 build has **no network permission** and no Google Drive client, so
  the optional Drive backup is not present.
* KDBX 4 (KeePassXC/KeePassDX) import is not implemented: it needs Argon2, Twofish
  and ChaCha20, none of which ship with the Android platform provider or are
  reachable as vetted libraries in this build environment. Writing them from
  scratch was judged worse than documenting the gap. CSV/JSON import covers
  KeePass 1.x CSV exports and KeePassXC CSV exports.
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
