# M_OHP1 — Keep contradictory wrist reacquisitions from splitting a press

Owner authorized the five milestones in order on Dec 22, 2026. No database migration, phone install or historical data rewrite in this build.

**Requirements:** POSE-6, POSE-13, SEG-2, SEG-6, CUE-7, DEV-12

The Dec 22 5:15 PM press had a high-confidence wrist well below its elbow at 19.819 and 19.852 seconds despite the opposite arm being overhead. This looked like returning to the rack. The filter uses the supporting elbow rather than requiring an unobscured far wrist; no guessed replacement wrist and no waiting for future frames.

Raw landmark replay of 22 sets: the Dec 22 5:15 PM press went from six to five in both live and after-set segmentation and the spoken count stopped at five. All other 21 streams had identical recorded replay outputs (counts, phase times, ROM, speeds, trim and words). Disabling the new guard reproduced all 22 baseline outputs. This compares against prior behavior; it does not imply every old count was correct.

## Verification

Both sides, weak evidence, Settings override and off switches, other lifts, rapid five-rep sets with and without a two-frame reacquisition through live speech and after-set localization.

Mutation checks: 5/5 caught by assertions, byte-identical restore=True. All eight local gates passed with `--rerun-tasks --no-daemon` in 3m 54s:

| Gate | Result |
|---|---|
| `:core:test` | 431/431 |
| `:core:jacocoTestReport` + `:core:jacocoTestCoverageVerification` | LINE 15906/16737 (95.03%) |
| `:core:evalSavedSets` | v6 65/71 shown counts correct, zero regressions. Dec 22 recordings checked separately; not in v6. |
| `:app:testDebugUnitTest` | 253/253, including Robolectric |
| `:app:assembleDebug` | 263,193,549 bytes, SHA-256 `6f4a5331e641a918e44c5eb587775a4b5919f51b1ce669930cc0ae3c29540fce` |
| `:app:verify16KbAlignment` | Pass, 7 arm64 libraries |
| `:app:checkNoAgplDependencies` | Pass |
| `:app:checkNoRealMediaInRepo` | Pass |

Synthetic 5 s video, Carbon at 8 fps, one request capped at 4,096 output tokens; valid=True. Tokens: 18298 in, 602 out, 0 thinking, 0 cached. 83209 ms. Estimated $0.08523. No personal media sent.

## Not run / Section 19

Section 19: one confirmed false split, not a general cure for obscured arms. No correction from the rejected pictures. The test does not establish speed accuracy.

- The connected emulator is unauthorized. Authorize a test emulator, disconnect personal devices, confirm only that emulator in `adb devices`, run `./gradlew :app:connectedDebugAndroidTest` and verify `FormCoachEmulatorEndToEndTest`.
- No physical workout, hardware fps, thermal or real cue latency measured. After backing up a test Pixel, install the verified build with `adb -s <serial> install --no-streaming -r <apk>`. Settings → Self-Test → Run Full 8-Point Self-Test (key validation calls the API). Record binding mode, pose throughput over 60 s (target ≥25 fps), cue logs and audio delay. Record five presses with a hold overhead and another five at touch-and-go speed. Compare the spoken count and the saved count, with and without plates.
