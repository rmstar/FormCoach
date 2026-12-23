# M_PSZ1 — Use a calibrated moving plate face before the body ruler

Owner authorized the five milestones in order on Dec 22, 2026. No database migration, phone install or historical data rewrite in this build.

**Requirements:** PLT-13, PLT-14, PLT-15, PLT-16, PLT-17, CUE-7, DEV-12

The calibrated model samples concentric rings of the selected plate, not the whole image. It looks for the measured color distribution, clear center and exterior, and distributed lighter markings concentrated on the printed ring. A second match at the same scale after movement is required. It does not recognize text or convert weight to diameter. The image arrays are the existing upright detector and motion frames. Only the label and size travel with the anchor.

### Visual evaluation (private inputs, Mac)

- The expanded local reference bank covers 61 photos, 20 brand/weight combinations: Fringe Sport, Kensui, TKO, Gopher Power Surge, Rogue Hi-Temp and PB Extreme. 330 detector and color crops were tested with synthesized translation, not actual video motion. Two of three 5 lb Kensui photos matched (mounted and face, not the oblique shot); no matches on the 58 other photos, including the blue 45 lb bumper. Development controls, not an independent accuracy estimate.
- At saved picks plus empty-bar candidates (67 boxes, 38 clips), real current/adjacent frames gave four visual matches: Dec 13 RDL 123 and Dec 14 squat 132 (diagnostics only; manual/cloud picks protected in the app), Dec 22 press 154 and RDL 157. No other overrides, including the three Dec 22 empty bars and rear squat stacks. The 13 Dec 17–18 videos are unlabeled size controls.
- Separate run without the saved picks: motion search and D-FINE on the Mac, then the production Kotlin matcher, on 39 clips (13 Dec 13–14, 13 Dec 17–18, 13 Dec 22). This approximates candidate selection without the phone's joint exclusions, retries or Android decoder. 28 clips yielded a candidate. Matched [154, 157]; no other overrides. Not counting a miss as a correct size.
- Production Kotlin tracker at the original saved boxes with the matched sizes: Dec 22 5:16 PM press 114.4 → 52.1 cm, 1.96 → 0.89 m/s; 5:22 PM RDL 87.8 → 40.0 cm, 1.51 → 0.69 m/s. Standard plate controls 55.7 cm and 42.0 cm. All four five reps and 100% lock. Empty 5:15 PM press: zero plate reps, so no plate measurement. At the independently selected boxes both also retained five reps at full lock: 52.1 cm / 0.86 m/s and 36.9 cm / 0.64 m/s respectively. Box selection still affects speed and travel. Values are medians across reps, not independently measured distances.

## Verification

Synthetic matching and counterexamples, same-color solid disk, wrong hub, clipped and stationary negatives, displaced confirmation, descriptor overrides, tracker scale, Room and production tracker remeasurement after a failed search.

Mutation checks: 6/6 caught by assertions, byte-identical restore=True. All eight local gates passed with `--rerun-tasks --no-daemon` in 3m 42s:

| Gate | Result |
|---|---|
| `:core:test` | 433/433 |
| `:core:jacocoTestReport` + `:core:jacocoTestCoverageVerification` | LINE 16014/16845 (95.07%) |
| `:core:evalSavedSets` | v6 65/71 shown counts correct, zero regressions. Dec 22 recordings checked separately; not in v6. |
| `:app:testDebugUnitTest` | 254/254, including Robolectric |
| `:app:assembleDebug` | 263,209,933 bytes, SHA-256 `47d1355de866b1902c16a7bdff4e9ae2f49d8abdb60f5bd99f161f985cd70893` |
| `:app:verify16KbAlignment` | Pass, 7 arm64 libraries |
| `:app:checkNoAgplDependencies` | Pass |
| `:app:checkNoRealMediaInRepo` | Pass |

Synthetic 5 s video, Carbon at 8 fps, one request capped at 4,096 output tokens; valid=True. Tokens: 18298 in, 630 out, 0 thinking, 0 cached. 38983 ms. Estimated $0.08579. No personal media sent.

## Not run / Section 19

Section 19: only the owner-confirmed blue Kensui 5 lb signature has a new calibration. Not a universal plate model. A same-pattern unknown brand could match. No override on weak evidence: existing size heuristic and its known errors remain possible. The detector’s 34% width limit, bad initial boxes, oblique views, clipping later in a set and box-height bias remain. Private references are not embedded. A video replay on the Mac is not the Pixel decoder or camera.

- The connected emulator is unauthorized. Authorize a test emulator, disconnect personal devices, confirm only that emulator in `adb devices`, run `./gradlew :app:connectedDebugAndroidTest` and verify `FormCoachEmulatorEndToEndTest`.
- No physical workout, hardware fps, thermal or real cue latency measured. After backing up a test Pixel, install the verified build with `adb -s <serial> install --no-streaming -r <apk>`. Settings → Self-Test → Run Full 8-Point Self-Test (key validation calls the API). Record binding mode, pose throughput over 60 s (target ≥25 fps), cue logs and audio delay. With uploads off, record five reps each of press and RDL with blue Kensui and then with a standard bumper, keeping the rim in frame. Inspect saved plate label and diameter, count and speeds; repeat with empty bar, edge-on plate and blue bumper, and re-measure. Confirm no small-plate override for controls and manual picks.
