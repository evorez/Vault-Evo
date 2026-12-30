# Evorez Vault — Architecture (Agent 2 build)

## Shape

```
core/   pure Kotlin/JVM — all cryptography, storage format, domain model,
        authenticator, generator, import/export, backup doctor, session logic
app/    Android layer — one Activity, framework views, Keystore integration
scripts/  Maven-free toolchain bootstrap, host test runner, APK builder
```

`:core` has **no Android dependency**. That is deliberate: every security-critical
component is exercised by the host JVM test suite (`scripts/test-core.sh`), which
is the only verification path available in a sandbox without the Android SDK.

## Container format (`.evorez`)

```
magic          "EVRX"
formatVersion  u16      (1)
flags          u16      (bit0 = key file used)
headerLength   u32
header         kdfId, cipherId, iterations, salt(32), iv(12),
               ciphertextLength, payloadSha256(32), vaultName,
               createdAt, modifiedAt, headerChecksum, headerHmac(32)
ciphertext     AES-256-GCM over the JSON vault document
```

* **Key schedule** — composite = SHA-256(SHA-256(passphrase) ‖ SHA-256(keyfile)),
  then PBKDF2-HMAC-SHA-256 (600 000 iterations by default) over a 32-byte random
  salt, producing a 32-byte encryption key and a 32-byte MAC key.
* **Header authentication** — the header is clear text (so a vault can be
  inspected without the passphrase) but authenticated: a SHA-256 checksum detects
  structural damage and an HMAC-SHA-256 under the MAC key detects tampering *and*
  a wrong passphrase.
* **Payload authentication** — AES-256-GCM with the entire container prefix as
  AAD, plus a SHA-256 of the plaintext recorded in the header.
* **Nonce discipline** — a fresh 12-byte GCM nonce is generated for every seal.
  An unlocked session keeps the derived keys and salt (never the passphrase), so
  edits re-seal without repeating PBKDF2; the nonce is never cached or reused.

## Session model

`SessionManager` is a pure state machine. Unlocking stores the decrypted `Vault`
plus the `VaultCodec.SessionKeys`. Locking wipes the key arrays and drops the
vault reference. The Activity also sets `FLAG_SECURE` and re-renders the lock
screen whenever the session locks.

## App layer

`MainActivity` extends `VaultApp`, which owns navigation, the session and the
store. Every screen is a function `VaultApp.showX(frame)` that rebuilds the view
tree, so "locked" literally means the decrypted views no longer exist.

## Why not Compose?

The Agent 2 sandbox cannot reach Google Maven, so Compose artifacts cannot be
resolved, compiled or verified. A framework-only UI produces a real, signed APK
today. `:core` is UI-agnostic, so a Compose layer can be added later without
touching the security model.
