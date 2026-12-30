# Third-party components and licences

Evorez Vault (Agent 2 build) links **no third-party runtime libraries**. The
APK contains only:

| Component | Source | Licence |
|---|---|---|
| Kotlin stdlib | JetBrains | Apache License 2.0 |
| Android framework classes | Google / AOSP | Apache License 2.0 |

Build-time only (never shipped): Kotlin compiler (Apache-2.0), d8/R8
(Apache-2.0), aapt2 (Apache-2.0), apksigner (Apache-2.0), android.jar stubs
(Apache-2.0).

No code was copied from KeePassDX, KeePassXC, Bitwarden, Proton Pass, Aegis,
Ente Auth, Notesnook or Standard Notes. Their formats and behaviour were
studied only to choose an interoperable import/export surface; all parsing code
here is original.
