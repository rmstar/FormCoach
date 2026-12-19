# M_PLT8 — Plate timing for the first review and an accurate offline summary

Approved Dec 18, 2026, 11:52 PM. Built Dec 19 on top of `fec6d9e`. No schema change, model switch, extra review request or history rewrite. Installed together with [M_TRK8](M_TRK8.md) on the Pixel 9 on Dec 19 at 00:27:32 Pacific. Package and data verified without opening the app; live check deferred due to a pre-existing saved-set issue.

## What changed

- **PLT-16, Section 0 #3:** In Settings → Threshold Editor → Plate Tracking, `pltTrackBeforeDebrief` defaults to 1 (on at ≥ 0.5). At set end, `OfflinePosePass` now tries local plate measurement before the first request in offline-first and offline-only modes. No early cloud lookup. A usable track stays in memory until the review decision. A miss can use new AI timing information or the eligible cloud fallback without repeating the motion scan. `GEMINI_FIRST` and the switch-off case keep the old order. Disabled plate tracking stays disabled.
- **GEM-3, GEM-8, REC-4:** If the usable plate track has more reps than the measured body track, use its phase timestamps for the first request's stills. Decode at raw recording time with `OPTION_CLOSEST`; keep body times for ties or fewer plate reps. The kinematic JSON stays body-only. The set-end token estimate and request preview use the planned number of stills after selection, not the number decoded.
- **FB-4, PLT-21, CUE-10:** Do not write provisional plate rows. Discard the measurement and pick for a wrong lift; otherwise apply the existing agreement rule **after** AI false-rep reconciliation. When the other counters agree against the plate, keep the body reps, pick and disagreement notice. Accepted plate reps inherit overlapping body flags and spoken cue marks. Saved-set and manual measurement paths still use the same tracker and vote.
- **GEM-4, CUE-7:** Stream successful AI summaries as before. Defer the local summary callback until the final count is known. For a measured plate track with no AI review, use that count in the callback, report, raw JSON and History. The failure reason and camera guidance survive. If body tracking could not measure the reps, report the speed measurement without praising unobserved form.

## Evidence

The regression test reproduced the old contradiction before the implementation: the plate found five, the request had zero stills and the local summary said three and no speed. The new tests use real segmentation, `BarbellPlateTracker`, Room and the request builder. They include an intercepted transport timeout through `RealGeminiClient` without a live call. See `PlateCountAgreementTest` and `RemeasureFromPlateRobolectricTest`.

**Dec 18, 11:02 PM side squat (set 145, owner: five reps).** On a Mac copy, replayed the saved landmarks and 1,198 decoded video frames (30 fps, full-range BT.709), using the phone's saved plate pick instead of running the detector. The real tracker, set-end pipeline and in-memory Room database ran under Robolectric with a simulated review timeout. No phone data was changed.

| Check | Result |
|---|---|
| Body tracking | 0 measured, 3 count-only; still 0 measured in the outgoing kinematics |
| Plate | 1 tracking pass, 5 measured reps, 67.24–73.68 cm travel; largest difference from stored travel 0.51 cm |
| First request | 20 still timestamps, 5 bottoms; explicit 8 fps, 11,200 estimated image tokens (20 × 560) |
| Raw bottom times | 4,796 / 10,630 / 17,064 / 21,964 / 26,298 ms. Each 4 ms earlier than the saved time, selecting the same 5 original video frames (indices 144, 319, 512, 659, 789), none a sync frame. |
| Callback and saved report | “Measured 5 back squat reps from the barbell plate. Body tracking couldn't check your form.” Camera guidance retained. |
| Live cost, latency, usage | $0 spent, no actual Gemini request or latency. At $4/M uncached input tokens the image portion alone would add about $0.045 here versus zero stills. |

This replay verifies timing, ordering, storage and the summary callback, not Android camera decoding, new detection, audible playback or model quality. Set 145 already held five plate reps; the old summary was wrong. The earlier Dec 18 10:55 PM rear squat (set 144) had no plate pick. Its 4-of-5 count and the lockout rule are separate work.

## Checks

Targeted mutation check: **21/21 caught by JUnit assertions**, original bytes restored. Compile failures were not counted as catches. All eight planned local gates ran with `--rerun-tasks --no-daemon` (3m 25s). No JUnit failures, errors or skips. The opt-in live smoke test returns without sending a request when not configured; see below.

| Local gate | Result |
|---|---|
| `:core:test` | 421/421 across 55 classes |
| `:core:jacocoTestReport` and `:core:jacocoTestCoverageVerification` | Line 94.97% (15,816/16,653); instructions 91.45% (112,465/122,978); branches 74.15% (9,008/12,149) |
| `:core:evalSavedSets` | No regressions; 65/71 shown counts correct (v6). This evaluates the count rule, not the timing of review requests. |
| `:app:testDebugUnitTest` | 241/241 across 32 classes including integration, robustness, request and Compose tests |
| `:app:assembleDebug` | 263,160,781 bytes (251.0 MiB), SHA-256 `97f5069806c3d55136aeacc33515f0c9167ac04791bf012c1c1933a01abb89c9` |
| `:app:verify16KbAlignment` | Pass, 7 arm64 libraries |
| `:app:checkNoAgplDependencies` | Pass |
| `:app:checkNoRealMediaInRepo` | Pass |

## Not run — manual preflight

- **Emulator UI:** Android Studio's connection to Medium Phone API 37.0 timed out; ADB reported `unauthorized`. In Device Manager start and authorize a test emulator, disconnect the personal Pixel from ADB, check that `adb devices` lists only the emulator as `device`, then run `./gradlew :app:connectedDebugAndroidTest`. Check `FormCoachEmulatorEndToEndTest` on the file source.
- **Live Gemini smoke:** no paid calls approved for this build. With a separate budget and the test key supplied via `FORMCOACH_GEMINI_API_KEY`, run `./gradlew :app:testDebugUnitTest --tests '*GeminiContractIntegrationTest.*Opt-in Live Gemini smoke test*' --rerun-tasks`. Verify the returned report, fps and token/latency figures in `app/build/reports/live_gemini_smoke_report.json`; the opt-in test returns early without a key.
- **Physical Pixel:** after approval, back up the app database and settings, install the verified APK with `adb -s <serial> install --no-streaming -r <apk>`, and run Settings → Self-Test → Run Full 8-Point Self-Test. Check startup logs, integrity and pre/post data differences. For a new side squat where the plate is visible, set uploads to Never and compare the spoken and stored summary with the measured rep count and speeds. Restore the previous upload policy. With a separately authorized new review check the first request's still count and latency in the inspector. No live-camera or audio code changed; no new hardware fps, binding, thermal or audio latency figures were measured.

## Limits and Section 19

The early track adds local work before the request. It can raise still-token use on previously occluded sets. A fallback to inline video after a Files API failure can reduce the actual still count. The review may see plate-timed images before a later disagreement rules out the plate count. A pick found only after the review cannot help that first request. No network retry, plate-size calibration, camera guidance or squat biomechanics changes. Section 19: this checks one owner-labelled count, not fault accuracy; the effect of the additional images on review quality, cost and latency needs a live comparison. Existing camera-framing validation remains open.
