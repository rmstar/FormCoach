# ADR 21: Editorial Minimal Light Shell with Dark Live-Capture Boundary

Date: 2026-12-28

## Context

FormCoach originally wrapped every screen in a single hardcoded dark color scheme (`HighContrastDarkColors` in `FormCoachApp.kt`) with 700+ inline `Color(0x...)` literals across `ui/` and `dev/`. While high-contrast dark is essential on the tripod camera screens (`Framing` and `Live`) for 3–4 m legibility (`PRD Section 11`), reading coaching cues, workout history, and settings benefits from the chosen **Editorial Minimal** aesthetic: light canvas (`#F8FAFE`), crisp white surfaces (`#FFFFFF`), deep ink (`#0D1931`), cobalt accents (`#194FDB` / `#2057DF`), soft tint pills (`#E6EEFF`), and tabular numerals (`tnum`).

Separately, `HomeScreen` previously included a set-count/height subtitle, a `Profile` button, and a collapsible developer-tools drawer, adding visual friction before recording. The owner chose a minimal 4-lift Field Guide on `Record` with explicit `Camera:` placement hints and `Lifter Profile` relocated into `Settings`.

## Decision

We will split FormCoach's theme contract into explicit semantic tokens with a dark live-capture boundary (`M_UX1`):

1. **Semantic theme layer (`ui/theme/`):** Replace the unused template files (`Color.kt`, `Type.kt`, `Theme.kt`) with `EditorialLightColors`, `CaptureDarkColors`, `EditorialTypography` (system `FontFamily.SansSerif` with `fontFeatureSettings = "tnum"` and zero added font dependencies or network fetches), and `LocalFormCoachColors` (`FormCoachSemanticColors`). Disable Android 12+ Material You dynamic color so every text/background pair maintains verified `≥ 4.5:1` WCAG AA contrast (`NFR-9`).
2. **Dark-capture boundary & system-bar contrast:** Keep `AppScreen.FRAMING_AND_ACTIVE_SET` on `CaptureDarkColors` (preserving `≥ 48 sp` rep counter/state and `≥ 32 sp` live cues). Sync status and navigation bar icon appearance via `WindowInsetsControllerCompat` inside `FormCoachTheme` alongside `enableEdgeToEdge()`, and set `#F8FAFE` as `android:windowBackground` in `res/values/themes.xml`. Temporarily keep `AppScreen.HISTORY` and `AppScreen.POST_SET_REVIEW` on `CaptureDarkColors` during `M_UX1`–`M_UX2` until `M_UX3` and `M_UX4` replace them, avoiding both throwaway recoloring and unreadable white-on-light intermediate commits.
3. **Compact 4-lift Record home (`RecordHomeScreen.kt`):** Replace `HomeScreen` with only the 4-lift Field Guide (`Deadlift`, `Back Squat`, `Bench Press`, `Overhead Press`) launching `FRAMING_AND_ACTIVE_SET` in one tap, with explicit `Camera:` hints and the `NFR-5` low-storage warning banner shown only when `< 2 GB` free. Move `Lifter Profile` to the top of `Settings` (`BackHandler` and save return to `Settings`). Add a dedicated top-down 45° foot-side bench diagram in `FramingGuideCard`.
4. **Accessible bottom navigation:** Upgrade `BottomNavBar` to rounded icons, labels, active soft-accent pill indicator, `≥ 48 dp` touch targets, `Role.Tab` / `selected` semantics, and parent-tab highlighting (`Record`, `History`, `Settings`, plus `Replayer` in Developer Mode).

## Status

Accepted

## Consequences

- **Positive:** Non-camera screens adopt a clean, high-contrast Editorial Minimal design with zero new dependencies (`SEC-2`, `OSS-3`) and no Room schema change.
- **Positive:** Live coaching and framing preserve 3–4 m readability (`PRD Section 11`), and `Record` becomes a single-purpose, one-tap launch screen.
- **Positive:** Automated WCAG luminance checks lock in contrast ratios across all semantic token pairs.
- **Negative:** An optional app-wide dark-mode toggle for non-camera screens is deferred; non-camera screens are light-only for now.
- **Negative:** `HISTORY` and `POST_SET_REVIEW` remain visually dark in intermediate commits `M_UX1`–`M_UX2` until `M_UX3` and `M_UX4` complete (mitigated by holding phone installation until `M_UX4`).

## References

- [PRD Section 6 (`FRM-1..9`), Section 11 (`Home`, `Settings`, `Lifter profile`), Section 14 (`NFR-5`, `NFR-9`, `NFR-10`)](../PRD.md)
- `app/src/main/java/com/example/formcoach/ui/theme/` (`Color.kt`, `Type.kt`, `Theme.kt`)
- [RecordHomeScreen.kt](../../app/src/main/java/com/example/formcoach/ui/RecordHomeScreen.kt), [FramingComponents.kt](../../app/src/main/java/com/example/formcoach/ui/FramingComponents.kt), [FormCoachApp.kt](../../app/src/main/java/com/example/formcoach/ui/FormCoachApp.kt)
- Milestone [M_UX1](../milestones/M_UX1.md)
