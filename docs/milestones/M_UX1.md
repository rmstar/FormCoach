# Milestone `M_UX1` — Editorial Minimal Theme, App Shell & Compact Record Home

**Date:** 2026-12-28  
**Owner approval:** Approved as Option A (`M_UX1` → `M_UX2` → `M_UX3` → `M_UX4` sequentially; move `Lifter Profile` to top of Settings; hold phone install until `M_UX4` completes).  
**Requirements:** Section 11 (`Home`, `Settings`, `Lifter profile`); preserves `FRM-1..9`, `CAM-7`, `OVL-1`, `SAFE-1`, `NFR-5`, `NFR-9`, `NFR-10`, `OSS-1..3`.  
**ADR impact:** Added [ADR 21](../adr/0021-editorial-minimal-light-shell-and-dark-capture-boundary.md) (supersedes none). Zero Room schema changes (`SCHEMA_VERSION = 13`, `versionCode = 13`). Zero new Gradle dependencies.

## 1. What was built

- **Semantic Editorial Minimal theme (`app/src/main/java/com/example/formcoach/ui/theme/`):**
  - Replaced unused template tokens in `Color.kt`, `Type.kt`, and `Theme.kt` with `EditorialLightColors`, `CaptureDarkColors`, `EditorialTypography` (Android system sans-serif with `fontFeatureSettings = "tnum"`), and `LocalFormCoachColors` (`EditorialSemanticColors` / `CaptureSemanticColors`). Dynamic color is disabled so contrast stays exact.
  - Added `WindowInsetsControllerCompat` status/navigation-bar icon syncing inside `FormCoachTheme` and updated `app/src/main/res/values/themes.xml` (`android:windowBackground = #F8FAFE`).
  - Replaced inline `HighContrastDarkColors` in `FormCoachApp.kt` with `AppScreen.usesDarkTheme()`, keeping `FRAMING_AND_ACTIVE_SET` dark permanently and temporarily scoping `HISTORY` and `POST_SET_REVIEW` to dark until `M_UX3` and `M_UX4` replace them.
- **Compact 4-lift Record home (`app/src/main/java/com/example/formcoach/ui/RecordHomeScreen.kt`):**
  - Replaced and removed the legacy 205-line `HomeScreen` in `FormCoachApp.kt`. Shows only the 4-lift Field Guide (`Deadlift`, `Back Squat`, `Bench Press`, `Overhead Press`) with custom Canvas lift glyphs, explicit **`Camera:`** placement lines (Bench Press: `45° to one side of your feet at bench height`), 1-tap launch to `FRAMING_AND_ACTIVE_SET`, `≥ 48 dp` `Record` pills, and the `NFR-5` low-storage banner only when `< 2 GB` free.
- **Bottom navigation & Settings → Lifter Profile (`FormCoachApp.kt`):**
  - Upgraded `BottomNavBar` to rounded icons (`Videocam`, `History`, `PlayCircle`, `Settings`), labels, soft active pill, top hairline divider, `Role.Tab` / `selected` semantics, `≥ 48 dp` targets, and parent-tab highlighting.
  - Added a **Lifter Profile** row at the top of `SettingsScreen` (`btn_settings_profile`) and routed `BackHandler` and `LifterProfileScreen` `onSave`/`onBack` back to `SETTINGS`.
- **Bench Press top-down 45° diagram (`app/src/main/java/com/example/formcoach/ui/FramingComponents.kt`):**
  - Migrated `FramingGuideCard` to `LocalFormCoachColors` (works on both light setup and dark camera overlays) and added a dedicated top-down `Head → Feet` bench-pad diagram with a 45° foot-side arc and camera marker.
- **Screen token migration:**
  - Migrated `FirstLaunchScreen`, `LifterProfileScreen`, `SetSetupScreen`, `ReplayerScreen` (keeping `CaptureBg` behind `SkeletonOverlay`), `SelfTestScreen`, `SettingsScreen`, `WorkoutDataSection.kt`, `ThresholdEditorScreen`, `UsageScreen.kt`, and `EvaluationScreens.kt` to `LocalFormCoachColors` (0 stray `Color(` / `Color.White` hits across all migrated screens in `FormCoachApp.kt`).

## 2. Tests added / updated

- `app/src/test/java/com/example/formcoach/RecordHomeAndThemeRobolectricTest.kt` (+5 tests): WCAG AA `≥ 4.5:1` luminance check across all Editorial Minimal and Capture token pairs, theme boundary check, compact 4-lift `RecordHomeScreen` (explicit `Camera:` hints, absence of removed clutter, `≥ 48 dp` targets, direct launch), low-storage banner + `2.0f` font-scale reflow, and Bench Press 45° top-down framing diagram.
- Updated `btn_home_profile` flows to `nav_settings` → `btn_settings_profile` in `FormCoachUiFlowRobolectricTest.kt` and `FormCoachEmulatorEndToEndTest.kt`.

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` + JaCoCo | UNCHANGED (green from `fcf93ca`) | 0 `:core` files changed; prior run 503/503, LINE 95.74% (18,524/19,349) |
| `:app:testDebugUnitTest` | PASS | 276/276 passed in 37 classes (0 failures, 0 errors, 0 skipped; +5 new tests) |
| `:app:lintDebug` | PASS | 0 errors, 0 warnings |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,437,056 bytes (254.1 MiB), SHA-256 `a6ffe48f8ae2bf8c…` |
| `:app:assembleRelease` | PASS | `app-release-unsigned.apk` 187,707,801 bytes (179.0 MiB), R8 minified & shrunk |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files outside `synthetic_fixtures` |

## 4. Not run

- **`:core:evalSavedSets` (`DEV-12`)** — not run (no `:core`, segmentation, rep counting, variant, or Gemini changes).
- **`:app:connectedDebugAndroidTest`** — not run (no emulator started; never run against the personal phone DB). Manual: `./gradlew :app:connectedDebugAndroidTest`.
- **`DEV-10` / physical Pixel hardware checks & manual live Gemini smoke test** — not run (no live pipeline or prompt changes; phone install intentionally held until `M_UX4`).

## 5. Known gaps & Section 19 items encountered

- No PRD Section 19 evaluation/ML items encountered.
- `HISTORY` and `POST_SET_REVIEW` intentionally stay on `CaptureDarkColors` until `M_UX3` and `M_UX4` replace them.
- Optional app-wide dark-mode toggle for non-camera screens is deferred.
