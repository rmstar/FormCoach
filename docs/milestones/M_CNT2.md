# M_CNT2 — Exclude a sustained squat walk-away before announcing another rep

Owner authorized the five milestones in order on Dec 22, 2026. No database migration, phone install or historical data rewrite in this build.

**Requirements:** SEG-2, SEG-4, SEG-6, CUE-7, DEV-12

The Dec 22 5:08 PM set was already saved as five by the later review and plate pass. Live and body segmentation had added a sixth event at 39.145 s after walking away. The check runs before publishing a rep and only uses frames recorded by that apparent return. No change to depth, heel or lockout coaching. The first five reps retained identical times, speeds and range of motion in both paths. Requested raw trim window (ms) changed from 42-42845 to 42-46812. The Dec 18 10:55 PM fifth squat remained intact.

Raw landmark replay of 56 sets: the Dec 22 5:08 PM squat went from six to five in both live and after-set segmentation and the spoken count stopped at five. All other 55 streams had identical recorded replay outputs (counts, phase times, ROM, speeds, trim and words). Disabling the new guard reproduced all 56 baseline outputs. This compares against prior behavior; it does not imply every old count was correct.

## Verification

Both directions through live counting and SetLocalizer, slow real squat after rest, one foot planted, hips stationary, mismatched direction, brief movement, occlusion, Settings and switch-off checks.

Mutation checks: 6/6 caught by assertions, byte-identical restore=True. All eight local gates passed with `--rerun-tasks --no-daemon` in 3m 51s:

| Gate | Result |
|---|---|
| `:core:test` | 435/435 |
| `:core:jacocoTestReport` + `:core:jacocoTestCoverageVerification` | LINE 16056/16888 (95.07%) |
| `:core:evalSavedSets` | v6 65/71 shown counts correct, zero regressions. Dec 22 recordings checked separately; not in v6. |
| `:app:testDebugUnitTest` | 254/254, including Robolectric |
| `:app:assembleDebug` | 263,209,933 bytes, SHA-256 `8f47031595cbc4d5c9bc1ecee949c37dba6c7373224bd3ab24a29ed4dbbbb25c` |
| `:app:verify16KbAlignment` | Pass, 7 arm64 libraries |
| `:app:checkNoAgplDependencies` | Pass |
| `:app:checkNoRealMediaInRepo` | Pass |

Synthetic 5 s video, Carbon at 8 fps, one request capped at 4,096 output tokens; valid=True. Tokens: 18298 in, 595 out, 0 thinking, 0 cached. 18516 ms. Estimated $0.08509. No personal media sent.

## Not run / Section 19

Section 19: requires a stationary phone and a visible lateral component. Straight toward-camera motion, brief departures and hidden feet can still get through. No attempt to infer bar release from an occluded wrist.

- The connected emulator is unauthorized. Authorize a test emulator, disconnect personal devices, confirm only that emulator in `adb devices`, run `./gradlew :app:connectedDebugAndroidTest` and verify `FormCoachEmulatorEndToEndTest`.
- No physical workout, hardware fps, thermal or real cue latency measured. After backing up a test Pixel, install the verified build with `adb -s <serial> install --no-streaming -r <apk>`. Settings → Self-Test → Run Full 8-Point Self-Test (key validation calls the API). Record binding mode, pose throughput over 60 s (target ≥25 fps), cue logs and audio delay. Film five squats from behind, re-rack, then walk diagonally out of shot. Verify five spoken and stored reps, no missed-rep event. Record a slow fifth after a long pause and confirm it still counts.
