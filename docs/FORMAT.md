# EVRX container — security review notes

> **Status: custom protocol, not a standard.** EVRX is a thin envelope that
> uses only standard primitives, but the *framing* (header layout, MAC
> placement, AAD construction, key schedule composition) is original to this
> project and has **not** been independently audited. Do not treat it as a
> replacement for KDBX 4 or an audited vault library. This document exists so
> the design can be reviewed and so a migration can be planned honestly.

## Byte layout

```
offset  size  field
0       4     magic            "EVRX"
4       2     formatVersion    u16, currently 1
6       2     flags            u16, bit0 = key file used
8       4     headerLength     u32
12      N     header           see below
12+N    M     ciphertext       AES-256-GCM payload + 16-byte tag
```

### Header (N bytes)

```
kdfId             u8      1 = PBKDF2-HMAC-SHA-256
cipherId          u8      1 = AES-256-GCM
iterations        u32     >= 100000, default 600000
salt              [32]    random per seal
iv                [12]    random per seal
ciphertextLength  u64     authenticated length of the ciphertext
payloadSha256     [32]    SHA-256 of the plaintext payload
nameLen           u32
vaultName         [nameLen] UTF-8
createdAt         i64     unix millis
modifiedAt        i64     unix millis
headerChecksum    u64     first 8 bytes of SHA-256(prefix with checksum field zeroed)
headerHmac        [32]    HMAC-SHA-256(macKey, prefix with checksum field zeroed)
```

`prefix` is every header field above except the trailing `headerHmac`.

## Key schedule

```
composite  = SHA-256(SHA-256(UTF-8 passphrase) || SHA-256(keyFileMaterial))   (no key file: SHA-256(passphrase))
derived    = PBKDF2-HMAC-SHA-256(composite, salt, iterations, 64 bytes)
encKey     = derived[0..32]
macKey     = derived[32..64]
```

## What each mechanism actually buys you

| Mechanism | Property | Caveat |
|---|---|---|
| AES-256-GCM | confidentiality + integrity of the payload | nonce reuse is catastrophic; a fresh random 12-byte IV is generated per seal, and the IV is never cached |
| AAD = container prefix | binds the header to the ciphertext | the header contains `ciphertextLength`, which is why sealing happens twice (a probe pass learns the length, the final pass authenticates the real header) |
| headerHmac | detects tampering *and* wrong passphrase before decryption | it is a MAC over a small public prefix; a wrong passphrase is distinguishable from tampering only by design intent |
| headerChecksum | detects accidental corruption without keys | deliberately **not** a security control (no key involved) |
| payloadSha256 | detects a corrupted plaintext after decryption | redundant with the GCM tag, kept as belt-and-braces |
| iteration count | password stretching | PBKDF2 is weaker than Argon2id against GPU attackers; 600k iterations is the OWASP 2023 number for PBKDF2-SHA-256 |
| key file | second factor | the key file is hashed as raw bytes; it is not memory-hard |

## Known weaknesses (honest list)

1. **PBKDF2, not Argon2id.** Chosen because the Android platform provider does
   not ship Argon2 and no vetted implementation is reachable in the build
   environment. This is the single biggest gap versus KDBX 4 defaults.
2. **Custom framing.** Composition bugs are exactly what audits find. The
   container has 153 host assertions (RFC/NIST vectors, tamper, truncation,
   wrong key, key file, re-seal) but assertion coverage is not an audit.
3. **No cipher agility.** `kdfId`/`cipherId` exist, but only one combination is
   implemented; `open()` refuses anything else rather than downgrading.
4. **Header leaks vault name and timestamps** in clear text by design (so the
   lock screen and Backup Doctor can inspect a file without the passphrase).
   Users who consider vault names sensitive should know this.
5. **Double encryption on seal** costs one extra GCM pass over the payload.
6. **Plaintext lives in JVM `ByteArray`/`String` memory** during
   (de)serialisation; the JVM does not guarantee wiping. `Bytes.wipe()` is
   best-effort hygiene, not a guarantee.
7. **No authenticated metadata protection** beyond the header (e.g. no
   per-item MACs) — the whole vault is one AEAD blob, which is fine for
   integrity but means every edit rewrites the whole file (and rewrites leave
   old ciphertext blocks in flash unless the filesystem discards them).

## Migration path (evaluated, not yet executed)

| Option | Verdict |
|---|---|
| **KDBX 4** (KeePassXC/DX) | **Adopted as an interoperability format (Phase 4), not the storage format.** Export/import goes through the maintained Kotpass library (`app.keemobile:kotpass`, MIT) in the Gradle/CI build; no KDBX cryptography is hand-rolled. EVRX remains the on-disk container. |
| **Tink** (Google, Apache-2.0) | Reviewed, maintained, and reachable in CI via Maven (`com.google.crypto.tink`). Good candidate for the AEAD/KDF layer, but Tink has **no vault format** — it would replace the crypto primitives, not the container design. |
| **AndroidX Security** (Tink-backed) | Suitable for the Android device layer (keystore-wrapped keys), not for a portable vault file. |
| **SQLCipher** | Needs native code; out of scope for a pure-Kotlin core. |

**Recommended plan, in order:**

1. Keep EVRX v1 as the on-disk format until a replacement round-trips every
   existing `.evorez` file (test vectors for v1 are in the host suite).
2. Add **Argon2id** as `kdfId = 2` behind a runtime-available check rather than
   replacing PBKDF2 for existing vaults (old vaults must still open).
3. Move AEAD/KDF plumbing to **Tink** where the library is available (CI and
   Gradle builds); keep a no-dependency fallback for the restricted build.
4. **Done (Phase 4):** KDBX 3.x/4.x import and export via the maintained
   **Kotpass** library (`app.keemobile:kotpass:0.13.0`). It lives in
   `core/src/kdbx` (Gradle/CI) with a no-library stub in `core/src/builtin`
   for the sandbox build. EVRX containers are untouched, and no second custom
   encryption format was introduced: KDBX is KeePass's own format.

## Compatibility promise

Any future format change must:

* keep opening every EVRX v1 file (the host suite contains seal/open round
  trips and a fixed-vault fixture check), and
* never silently downgrade: an unknown `kdfId`/`cipherId` must be refused with
  an explicit "unsupported" result, which `VaultCodec.open` already does.

## Tooling provenance (sandbox build)

The sandbox build (`scripts/build-apk.sh`) is a *bootstrap* path; the canonical
build is Gradle + GitHub Actions, where every dependency is resolved from
Google Maven / Maven Central with published checksums.

| Tool | Origin in the sandbox | Provenance check |
|---|---|---|
| Kotlin compiler 2.5.0 | npm `kotlin-compiler` tarball, extracted to `~/.vault-toolchain/kotlin-compiler` | jar manifest reports `Implementation-Vendor: JetBrains`, `Implementation-Title: kotlin-compiler`, `Implementation-Version: 2.5.0`; sha256 `44a42f73…c44348` |
| d8 / apksigner | `MagicFoundation/PlatformSDKs` (mirror of Android build-tools jars) | both carry `Created-By: soong_zip` (AOSP build system); `apksigner.jar` manifest `Main-Class: com.android.apksigner.ApkSignerTool`; sha256 `e0c2803f…a832ce` and `eefdd6ae…5123a` |
| aapt2 | npm `aaptjs3` package (prebuilt AOSP binary) | built by AOSP clang (`Android (14863223, … based on r584948b)`); sha256 `e4dff606…c28be3f` |
| android.jar | `Reginer/aosp-android-jar` (android-34 stubs) | compile-time only, never executed or shipped; sha256 `d6b3248f…9bdf396` |
| JDK 21 | PyPI `jdk4py` (Eclipse Temurin) | `java -version` reports Temurin 21.0.13.1+2 LTS |

**Conclusion:** the sandbox tools are unofficial mirrors of official artifacts.
They were used only to produce a debug APK while the SDK was unreachable. The
Gradle + Actions path is the one that resolves official, checksummed artifacts
and is now green, so future builds should be taken from CI.
