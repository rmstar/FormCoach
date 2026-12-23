# M_FRM2 — Overhead press headroom warning before the set

Owner authorized `M_PLT9`, `M_PSZ2`, `M_FRM2`, and `M_FB1` in order on Dec 22, 2026. No database migration, phone install, or historical data rewrite in this build.

**Requirements:** FRM-6, FRM-9, TRK-3, CUE-7, Section 0 #3

## Root cause

In `FramingEvaluator.evaluateBarRegionClearance`, `OVERHEAD_PRESS` clamped `approxArmLenNorm` to `0.48–0.62 × torsoLenPx` and multiplied by `1.2` (`0.58–0.74 × torsoLenPx`), about half the real reach needed above the nose for full arm lockout plus a `45 cm` bumper radius. Every single one of the owner's `22` saved overhead press sets therefore passed `barRegionVisible = true` on `100%` of frames, including sets whose plates went off the top edge (`set 29`, `125`, `126`, `133`). Across all `22` saved sets (all portrait), standing `noseY / torsoLen` showed a clean `0.52`-wide gap: `1.28–1.81` on the `6` clipped/tight sets (`125`: `1.28`, `126`: `1.44`, `29`: `1.53`, `30`: `1.60`, `133`: `1.61`, `17`: `1.81`) vs `2.33–4.56` on all `16` clean-headroom sets (`128`: `2.33`, `18`: `2.35`, `130`: `2.60`, `153`: `2.67`, `154`: `3.01`, `53–87, 155`: `3.22–4.56`).

## What was built

- **Named Settings threshold (`core/.../config/Thresholds.kt`, under *Framing*):** `frmOhpMinHeadroomTorsoRatio` (default `2.0`; `0.0` falls back to the legacy arm-length check only).
- **Framing check (`core/.../pose/FramingEvaluator.kt`):** Extracted `hasOverheadPressHeadroom` and `torsoLengthPx`, adding the `nose.y >= (ratio * torsoLenPx) / frameHeightPx` floor alongside the legacy check. Moved the OHP `!barRegionVisible` guidance ahead of `!distanceOk` so it is never shadowed by a distance or camera-height message.
- **Pre-set spoken camera check (`core/.../pose/TrackingCheck.kt`):** Added `OHP_LOW_HEADROOM_MESSAGE` (`"I can see you, but there isn't enough room above your head for the press. Step back or tilt the phone up so the plates stay in the picture."`). Following `M_TRK8`'s `SQUAT_SIDE_ON_MESSAGE` pattern, after `NO_LIFTER` and `PARTS_HIDDEN` pass, checks upright standing frames whose visible wrists are not already pressed overhead (`max(wrist.y) >= nose.y - 0.05`, without requiring feet since OHP does not require ankles). When `>= frmTrackingCheckMinSeenFraction` of those frames fail `hasOverheadPressHeadroom`, returns `TrackingCheckVerdict.GOOD` with `OHP_LOW_HEADROOM_MESSAGE` (automatically spoken aloud and rendered amber in `FormCoachApp.kt:2290`). Warning-only: does not change rep counting, `FormCueGate`, or `LiveNotices.startNotFound`, and respects `FRG-7/FRG-8` (no persistent framing color banner).

## 118-set production-Kotlin landmark replay

Replayed all `22` `OVERHEAD_PRESS`, `56` `BACK_SQUAT`, and `40` `DEADLIFT` landmark recordings in `index.json` using `FRM2/after.jar` (comparing default `2.0` vs off-switch `0.0`):

- **OHP (`22` sets):** Exactly **6/6** tight/clipped sets triggered `OHP_LOW_HEADROOM_MESSAGE` (`set 17`: `395/465` barFalse, `set 29`: `439/442`, `set 30`: `574/581`, `set 125`: `236/236`, `set 126`: `374/385`, `set 133`: `743/743`). All **16/16** clean-headroom sets stayed `lowMsg=false` (`18, 128, 155` kept their prior `NO_LIFTER` / `PARTS_HIDDEN` verdicts).
- **Off-switch (`0.0`):** `0` `barFalse` frames and `0` `lowMsg=true` across all `22` OHP sets.
- **Non-OHP (`56` squat + `40` deadlift):** **`0/96`** diffs between `ON` and `OFF`.

## Verification

- **Unit tests:** Added `OverheadPressHeadroomTest` (clean vs tight portrait headroom, `FormCueGate` open, zero-disable, `PARTS_HIDDEN` priority, non-OHP unaffected, mid-press wrist filter, live 2-rep counting on tight frame, Settings `DESCRIPTORS` round-trip). Updated `OverheadPressRulesAndLiveTest` (`720×1280` portrait), `GeometryAndSmoothingTest` (`720×1280`, `scalePxPerCm = 4.3` for OHP so all 6 `FRM-1..6` pass realistically), and `TrackingCheckTest` (matching `M_TRK8`'s advisory expectation for the tight `1280×720` default OHP fixture).
- **Mutation checks:** **6/6** caught by assertions, `byte-identical restore=True`.
- **All eight local Section 15.2 gates (`--rerun-tasks --no-daemon`, `3m 40s`):**

| Gate | Result |
|---|---|
| `:core:test` | 444/444 |
| `:core:jacocoTestReport` + `:core:jacocoTestCoverageVerification` | LINE 16383/17222 (95.13%) |
| `:core:evalSavedSets` | v6 65/71 shown counts right, zero regressions |
| `:app:testDebugUnitTest` | 255/255, including Robolectric |
| `:app:assembleDebug` | 263,259,085 bytes, SHA-256 `0496857fa21ca968164440139b18b862481c6a041406a1515858d562f90c8ea8` |
| `:app:verify16KbAlignment` | Pass, 7 arm64 libraries |
| `:app:checkNoAgplDependencies` | Pass |
| `:app:checkNoRealMediaInRepo` | Pass |

- **Synthetic live-service smoke test:** Synthetic 5 s clip, `gemini-4-carbon` at `8 fps`, capped at `4,096` output tokens; `valid=True`. Tokens: `18,298` in, `623` out, `0` thinking, `0` cached. Latency: `141,541 ms`. Estimated cost: **`$0.085652`**. No personal media sent.

## Not run / Section 19

- **Not run:** Physical phone test saying `"Coach, check camera"` before an overhead press (deferred until the owner approves installing the combined build). Manual step after install: select Overhead Press, stand close enough that your head is in the top quarter of the screen, say `"Coach, check camera"`, confirm the spoken warning and amber pill; tilt the phone up / step back and confirm `"Tracking looks good."`.
- **Section 19 / limits:** Assumes standard `45 cm` bumper reach; the warning only fires when the lifter runs `"Coach, check camera"` / taps Check Camera (per `FRG-7/FRG-8`, no persistent framing color banner is shown).
