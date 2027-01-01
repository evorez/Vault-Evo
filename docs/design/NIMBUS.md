# NIMBUS — Vault Evo design system (Phase 7)

NIMBUS is the design language the app is built with now: an iOS-inspired,
translucent, optically layered personal-security UI. It is implemented entirely
in framework views on top of the existing single-Activity architecture — no
Compose, no new runtime libraries, minSdk 26 unchanged.

## Layers

| Layer | File | Responsibility |
| --- | --- | --- |
| Tokens | `ui/Theme.kt` | palette, theme modes (Dark / AMOLED / Light), accent, type scale, `Ui.dp/sp/rounded/glass/accentPanel/accentPill/mix/alpha` |
| Materials | `ui/design/Material.kt` | `OpticalTier` FULL / BALANCED / LITE and `Material.plate/glass/accent/sheet` |
| Motion | `ui/design/Motion.kt` | springs, `PressFeedback`, haptic `tick`, reduce-motion policy |
| Backdrop | `ui/design/Aurora.kt` | the drifting aurora field behind every screen |
| Icons | `ui/design/Icons.kt` | vector glyph set (`Icon`, `IconView`) |
| Controls | `ui/design/Controls.kt` | card, chip, switch, slider, segmented, field, secure input, search, ring, meter, builder DSL |
| Navigation | `ui/design/NavLens.kt` | `NimbusNav`: floating glass bar with a draggable liquid lens |
| Overlays | `ui/design/Overlays.kt` | `NimbusOverlay`, `NimbusHost`, sheets, dialogs, context menus, pills |
| Insets | `ui/design/SafeArea.kt` | status/nav bar insets and bar icon tinting |

## Optical tiers

The materials degrade in three measured steps instead of one blur switch.
`OpticalTiers.current` is resolved once per process from the device, and can be
forced for verification (`OpticalTiers.override`) so CI can capture every tier.

| Tier | Detected when | What is drawn |
| --- | --- | --- |
| `FULL` | not low-RAM, ≥ 2 GB RAM, API ≥ 29 | translucent glass fill, top specular crescent, hairline rim, three-glow aurora drifting ambiently |
| `BALANCED` | < 2 GB RAM, or API < 29 | translucent glass fill and rim (no specular crescent), two-glow aurora |
| `LITE` | low-RAM device flag | flat tinted plates, single static aurora wash, **no invalidations at all** |

The tier is resolved once per process by `OpticalTiers.detect(context, totalRam,
lowRam, apiLevel)` and can be forced with `OpticalTiers.override` (1/2/3) so CI
can capture every tier. No screen ever enables a software layer
(`LAYER_TYPE_SOFTWARE`) to fake glass — that is a known frame-pacing hazard.

No screen ever enables a software layer (`LAYER_TYPE_SOFTWARE`) to fake glass.

## Motion architecture

* Every spring lives in `Motion.spring(from, to, config, onUpdate)` — an
  analytic critically/under-damped spring (no frame-count assumptions), with
  `Motion.Spring.SNAPPY / STANDARD / GENTLE / BOUNCY`.
* `Motion.springOn(view, …)` is the view-aware variant the controls use: at most
  two live springs per view and `Motion.MAX_LIVE_SPRINGS` (10) process-wide.
  Beyond that a spring settles immediately instead of stacking animators.
* The aurora backdrop follows the last touch with a specular highlight
  (`AuroraView.onTouchAt`, fed by `NimbusHost`), fading out a moment after the
  finger lifts.
* `Motion.reduceMotion` is the single gate: it is `true` when the system animator
  duration scale is 0 **or** the user turned on *Reduce motion* in Settings. When
  it is on every spring applies its target in one step and every transition is
  skipped — no partial animations.
* `PressFeedback.attach` gives every interactive control a spring press depth
  (0.97 scale), a translucent accent wash (pressed glass), and a release spring
  whose duration carries the finger velocity (fast flick 140 ms, settled press
  240 ms).
* The liquid navigation lens (`NimbusNav`) drags with the finger, rubber-bands
  past the ends, flings and snaps to the nearest tab, and morphs its width to the
  selected slot.
* The 50-item motion checklist is tracked individually in
  `docs/design/PHASE7-PROGRESS.json` with the file that implements each item and
  the device test that exercises it.

## Visual verification (checkpoint F)

Rendering is never simulated. `VisualCaptureTest` (instrumented, API 35 emulator)
draws the live `decorView` into a bitmap on the main thread and writes PNGs to
the app's external files directory, which CI publishes as the
`evorez-vault-nimbus-screenshots` artifact:

* onboarding, lock screen — Dark / AMOLED / Light
* every tab (Home, Vault, Notes, Security, Settings) — Dark / AMOLED / Light
* password generator sheet, context menu, three optical tiers, authenticator,
  item editor

An interaction recording is captured by `interactionRecordingDriver`: real tab
switches, a synthetic drag across the navigation lens, and a sheet open/close
while `adb shell screenrecord` records the device. The MP4 is published next to
the screenshots.

Performance is measured on the device, not estimated: `PerformanceMeasurementTest`
times a software frame draw of the decor view and each tab switch and writes
medians to `nimbus-perf.json` in the same artifact.

## State of the redesign

Redesigned: shell, Home, Vault list + item rows, Notes, Security, Settings,
authenticator (rows, manual entry, QR confirm), item editor, note editor,
developer vault, generator (sheet + screen), onboarding, lock screen, re-key,
KDBX import/export, backup + Backup Doctor, import + preview, passkeys,
autofill security, autosave confirmation, QR scan, bulk actions, context menus.

The developer vault keeps its existing structure (secrets cards, certificate
pins) and gains the NIMBUS header/back control; its internal cards are already
glass.
