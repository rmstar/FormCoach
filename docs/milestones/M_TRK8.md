# M_TRK8 — Camera check for standing side squats

Approved 2026-12-19 00:15 Pacific with the exact wording below and a combined Pixel 9 installation with M_PLT8 (`92fe32f`). No database migration, new threshold, model call, or live coaching rule.

## Behavior and tests

**TRK-1, TRK-2, TRK-3, TRK-5, FRM-2, CUE-7.** When the Back Squat camera check passes and the lifter is standing side-on, `TrackingCheck.evaluateBeforeSet` keeps the `GOOD` verdict but returns this message instead of “Tracking looks good.”:

> I can see you standing. From the side, the plates may hide you as you squat. Check that your hips and knees stay visible at the bottom.

The view is still valid. No recording starts from this command. Missing parts, no lifter and too few frames still take priority. The same sentence is spoken and shown by the existing camera screen. No change to the checks after Start or to the first-rep warning.

The rule uses the existing `frmTrackingCheckWindowSec` (2 s), `frmTrackingCheckMinFrames` (10), and `frmTrackingCheckMinSeenFraction` (80%). Among frames with a pose, the required share must show an upright lifter (`StandingSize.uprightStandingHeightPx`). Judge the angle on those frames with the same `SquatVariantClassifier.dominantViewAngle` as Review. At least one qualifying frame is required even if the threshold is set to zero. This is a general caution about possible occlusion, not detection of a plate or a prediction of the following rep.

`TrackingCheckTest` tests the exact words, visibility verdict, three classified angles, crouching, flicker, other lifts and the adjustable window/share boundary. The oblique fixture uses staggered feet and checks the classifier result explicitly because the synthetic oblique preset only applies to bench. `FormCoachUiFlowRobolectricTest` exercises the spoken command through the actual Compose flow, checks one utterance and matching visible text, then checks that only Start begins the set. Both suites reproduced the previous generic response before the change.

## Dec 18 replay

The same production check ran before and after on saved raw landmarks from the start of each recording. These are proxies for the standing preview; the exact frames at the time of the voice command are not stored.

| Set | Recent windows ending at 2.0 / 2.5 / 3.0 s | Results |
|---|---|---|
| 10:55 PM behind (144) | 0/33, 0/34, 0/35 side | Generic confirmation unchanged in all three. |
| 11:02 PM side (145) | 33/33, 33/33, 32/32 side and upright | New caution replaces generic confirmation at 2.0 and 2.5 s. At 3.0 s, knees were seen in 25/32 (78.1%): “I can't see your knees. Something may be in the way.” still takes priority. |

**Dec 17 cross-check:** the 9:51 PM side squat (141) showed why the visibility share should not be an angle threshold. Only 24/38, 21/36 and 18/35 frames were classified side-on, but the dominant angle in all three windows was side. The final version gives the caution in all three. The 9:55 and 9:59 PM sets (142, 143) retain the missing-lifter warning. The 9:38, 9:42 and 9:46 PM rear sets (138–140) retain the normal confirmation. These short, overlapping windows are a regression check, not an accuracy estimate.

## Checks

Targeted mutation check: **13/13 caught by JUnit assertions**, original bytes restored. Compile failures were not counted as catches. All eight planned local gates ran with `--rerun-tasks --no-daemon` (3m 27s). No JUnit failures, errors or skips. The opt-in live smoke test returns without sending a request when not configured; see below.

| Local gate | Result |
|---|---|
| `:core:test` | 424/424 across 55 classes |
| `:core:jacocoTestReport` and `:core:jacocoTestCoverageVerification` | Line 94.98% (15,822/16,659); instructions 91.46% (112,528/123,039); branches 74.18% (9,023/12,163) |
| `:core:evalSavedSets` | No regressions; 65/71 shown counts correct (v6). This evaluates count stability, not the wording of a pre-set check. |
| `:app:testDebugUnitTest` | 241/241 across 32 classes including integration, robustness, request and Compose tests |
| `:app:assembleDebug` | 263,160,781 bytes (251.0 MiB), SHA-256 `c2ee5291e8309e9ef3efd0b6b16be2a38bacd0f3574c0955001c6619c587b648` |
| `:app:verify16KbAlignment` | Pass, 7 arm64 libraries |
| `:app:checkNoAgplDependencies` | Pass |
| `:app:checkNoRealMediaInRepo` | Pass |

## Not run and manual steps

- **Instrumented UI:** the local API 37 emulator reported `unauthorized` in ADB. Authorize the test emulator, disconnect personal devices from ADB, verify only the emulator is listed as `device`, then run `./gradlew :app:connectedDebugAndroidTest` and check `FormCoachEmulatorEndToEndTest`.
- **Paid Gemini smoke:** not authorized. Zero paid test calls, $0, no live token or review latency figures. With budget approval and the test key supplied via `FORMCOACH_GEMINI_API_KEY`, run `./gradlew :app:testDebugUnitTest --tests '*GeminiContractIntegrationTest.*Opt-in Live Gemini smoke test*' --rerun-tasks` and inspect `app/build/reports/live_gemini_smoke_report.json`.
- **Physical preflight and audio:** defer launch until the existing saved-set issue below is resolved. Then run Settings → Self-Test → Run Full 8-Point Self-Test, record binding mode and sustained fps, and enable Hands-Free Voice Commands. On Back Squat, stand side-on in clear view and say “Coach, check camera.” Verify the exact caution is audible once and visible, no recording begins, hidden knees get their own warning, and the rear view still gets the generic confirmation. Run a 60 s camera fixture, check ≥25 pose results/s in diagnostics and measure cue delay from the cue log. Verify a new offline set's measured count, summary and bar speed as described in M_PLT8. No physical fps, thermal or TTS latency measurement is claimed.

## Section 19 and limits

The side warning describes a risk, not a guarantee that tracking is reliable through the rep. Existing angle, posture and visibility thresholds have not been recalibrated. FRG-9 camera guidance still needs wider validation. This change does not fix missing squat reps or turn on lockout feedback.

## Combined installation and independent saved-set issue

Installed the combined M_PLT8 + M_TRK8 APK on the Pixel 9 at 00:27:32 Pacific on Dec 19 (`versionCode=13`). The installed base APK matched the SHA-256 above. The pre/post backups (`scratch/m_trk8/phone_before_install`, `phone_after_install`) passed integrity checks and matched on all 15 tables (136 sets, 284 reviews), Settings (53,778 bytes) and the 640-file listing. No launch, backfill or paid request was made. The process was confirmed stopped.

**Why no cold launch:** Before this install, the Dec 18 11:02 PM side squat (145) lost its `PLATE_TRACKED` label after a failed re-analysis. Compared to the M_DEPTH3 post-install backup, only `analysis_source` changed in the set row; all five rep rows were identical. On a failed review `reanalyzeExistingSetUnguarded` passes `plateTracked=false` to `recordAnalysisOutcome`. Startup repair skips plate sets by that label, not by what the rep rows contain. Set 145 lacks the version-25 repair marker and is eligible for repair from landmarks, which previously yielded only a count of three. Startup can also retry a recent rules-only review automatically. Neither issue is addressed in this milestone; no manual data repair was done. The Dec 18 10:55 PM rear squat (144) already had a successful five-rep AI review before installation; its body count is still four.

Resolved in [M_PLT8B](M_PLT8B.md): the source label was restored and all five original rows survived cold launch, with no automatic review.
