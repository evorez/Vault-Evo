# Evorez Vault — Security Model

## What protects user data

| Layer | Mechanism |
|---|---|
| Master secret | User passphrase (+ optional key file), never stored |
| Key derivation | PBKDF2-HMAC-SHA-256, 600 000 iterations, 32-byte random salt |
| Confidentiality | AES-256-GCM (platform provider) |
| Integrity | GCM tag + header HMAC-SHA-256 + payload SHA-256 |
| Header authenticity | MAC key derived from the passphrase |
| Device layer | Android Keystore (hardware-backed where available) for non-secret preferences and an optional biometric envelope |
| Screen capture | `FLAG_SECURE` on the Activity |
| Clipboard | Secrets copied to clipboard are cleared after 30 s |
| Backups | `allowBackup=false` + full `data-extraction-rules` exclusion |
| Audit log | Encrypted inside the vault container, credential-scrubbed |

## Explicit non-goals / limitations

* No custom cryptographic algorithm is invented; every primitive is a published
  standard from the platform provider.
* The Agent 2 build has **no network permission** and no Google Drive client, so
  the optional Drive backup is not present.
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
