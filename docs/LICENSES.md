# Third-party data and licences

Evorez Vault is written from scratch and depends on no AndroidX, Google Play
Services or network library at runtime. Third-party artefacts redistributed
inside the app: a public-suffix data file and, in the Gradle/CI build, the ZXing
QR decoder, the AndroidX Credential Manager provider, and the Kotpass KDBX
library. Their licences and provenance are recorded here.

## Public Suffix List (PSL)

| Field | Value |
|---|---|
| File | `core/src/main/resources/public_suffix_list.dat` |
| Source | <https://publicsuffix.org/list/public_suffix_list.dat> (fetched via the `publicsuffix/list` repository) |
| Licence | Mozilla Public License 2.0 (MPL-2.0) |
| Size | 355,855 bytes, 10,637 rules (334 wildcard / exception rules) |
| Used by | `core/.../autofill/PublicSuffix.kt` → `AutofillPolicy` |

The PSL is used **offline and read-only**: `PublicSuffix` parses the file bundled
in the APK at startup and answers "what is the registrable domain of this host?"
questions without any network access. No PSL content is sent anywhere and no
network update is performed.

MPL-2.0 is a file-level copyleft licence: the PSL data file itself remains under
MPL-2.0 (its original header comment is preserved verbatim at the top of the
file), while Evorez Vault's own code that merely *reads* the file is unaffected
and remains under the project's own licence. The PSL's terms also require that
the licence text be made available; a copy is included at
<https://www.mozilla.org/en-US/MPL/2.0/> and the PSL project's own
`LICENSE` file accompanies the upstream list. No modification is made to the
list contents beyond what the upstream file already contains.

Because the file is checked into the repository, its provenance and checksum
can be audited independent of any build:

```
sha256sum core/src/main/resources/public_suffix_list.dat
```

## Toolchain (development only, not redistributed)

The build uses a Kotlin compiler, an Android SDK `android.jar` (API 34), `d8`,
`aapt2` and `apksigner`. These are development-time tools and are not shipped
inside the APK. Their provenance and checksums are recorded in the build
notes/scripts; the canonical build is the Gradle wrapper pinned in
`gradle/wrapper/gradle-wrapper.properties`, running on GitHub Actions.

## ZXing core (QR decoder)

| Field | Value |
|---|---|
| Coordinate | `com.google.zxing:core:3.5.3` |
| Licence | Apache License 2.0 |
| Source | <https://github.com/zxing/zxing> |
| Used by | `app/.../qr/QrDecoderBridge.kt` — preferred QR decoder at runtime |

ZXing core is a pure-JVM library with no Android dependency. It is pulled in by
Gradle in CI (`app/build.gradle.kts` → `libs.zxing.core`). The sandbox build
(`scripts/build-apk.sh`) cannot reach Maven, so that build compiles without the
jar and the app falls back to its own pure-Kotlin `QrDecoder`; the bridge
detects at runtime which decoder is available. Only the QR decoder is used
(scanning + reading), and no image data leaves the device either way.

## What is deliberately absent

- No AndroidX / Jetpack libraries (the UI uses framework Views only).
- No Google Play Services, Firebase, analytics, crash reporting or ads.
- No networking library: the manifest declares no `INTERNET` permission and the
  app performs no network requests.
- No bundled fonts or icon assets beyond the app's own vector drawable.

## Kotpass (KDBX / KeePass 2.x library)

| Field | Value |
|---|---|
| Coordinate | `app.keemobile:kotpass:0.13.0` |
| Licence | MIT |
| Source | <https://github.com/keemobile/kotpass> |
| Used by | `core/src/kdbx/.../KdbxEngine.kt` — KDBX 4.x import/export |
| Transitive | `com.squareup.okio:okio:3.9.0` (Apache-2.0), `org.redundent:kotlin-xml-builder:1.9.1` (Apache-2.0) |

Kotpass implements the KeePass KDBX 3.x/4.x format (including Argon2, AES-KDF,
AES/ChaCha20 and Salsa20) in Kotlin. It is resolved by Gradle in CI and is not
present in the sandbox build, which compiles the no-library stub in
`core/src/builtin`. No KDBX cryptography is implemented in this repository.

## AndroidX Credential Manager (`androidx.credentials`)

| Field | Value |
|---|---|
| Coordinate | `androidx.credentials:credentials:1.5.0` |
| Licence | Apache License 2.0 |
| Source | <https://developer.android.com/jetpack/androidx/releases/credentials> |
| Used by | `app/src/credentials/.../EvorezCredentialProviderService.kt` |

Provides the `CredentialProviderService` / `PendingIntentHandler` API used to
integrate with Android's Credential Manager (passkeys and passwords). Resolved
by Gradle in CI; the sandbox build does not compile `app/src/credentials`.
