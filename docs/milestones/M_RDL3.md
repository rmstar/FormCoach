# M_RDL3 — Label consistent top-start deadlifts as RDLs without a cloud review

Owner authorized the five milestones in order on Dec 22, 2026. No database migration, phone install or historical data rewrite in this build.

**Requirements:** SEG-8, GEM-2, CUE-7, DEV-12

Only the label changes. Count, phase times, rules and cue policy are untouched. A failed re-review still preserves the saved record.

Replayed 40 saved deadlift landmark streams with the default conventional label and no model hint: 14/15 RDL comparisons identified, including Dec 22 5:21, 5:22 and 5:23 PM (five reps each). The occluded Dec 17 9:27 PM set had no completed body reps; no inference. Zero switches across 25 floor comparisons. All 40 sets retained the same live and offline rep phases, counts, trim windows and speech as before.

## Verification

Synthetic real top and floor cycles, mixed starts, failed and uncounted reps, Settings controls, pins, visual correction, Room offline saves and repair.

Mutation checks: 5/5 caught by assertions, byte-identical restore=True. All eight local gates passed with `--rerun-tasks --no-daemon` in 3m 44s:

| Gate | Result |
|---|---|
| `:core:test` | 429/429 |
| `:core:jacocoTestReport` + `:core:jacocoTestCoverageVerification` | LINE 15880/16713 (95.02%) |
| `:core:evalSavedSets` | v6 65/71 shown counts correct, zero regressions. Dec 22 recordings checked separately; not in v6. |
| `:app:testDebugUnitTest` | 253/253, including Robolectric |
| `:app:assembleDebug` | 263,177,165 bytes, SHA-256 `829153e16e9c054dd1458b4b05c0827c2984736d9d72ee7f8a93b01e9040a524` |
| `:app:verify16KbAlignment` | Pass, 7 arm64 libraries |
| `:app:checkNoAgplDependencies` | Pass |
| `:app:checkNoRealMediaInRepo` | Pass |

Synthetic 5 s video, Carbon at 8 fps, one request capped at 4,096 output tokens; valid=True. Tokens: 18298 in, 614 out, 0 thinking, 0 cached. 108108 ms. Estimated $0.08547. No personal media sent.

## Not run / Section 19

Section 19: historical labels are comparisons, not new ground truth. Top-start touch-and-go and conventional pulls without a visible floor rest can remain ambiguous. A single or hidden rep is not enough by default. First synthetic request did not produce a valid review after 100628 ms. No usage returned; reserved $1 against the $10 ceiling. Separate retry reported above.

- The connected emulator is unauthorized. Authorize a test emulator, disconnect personal devices, confirm only that emulator in `adb devices`, run `./gradlew :app:connectedDebugAndroidTest` and verify `FormCoachEmulatorEndToEndTest`.
- No physical workout, hardware fps, thermal or real cue latency measured. After backing up a test Pixel, install the verified build with `adb -s <serial> install --no-streaming -r <apk>`. Settings → Self-Test → Run Full 8-Point Self-Test (key validation calls the API). Record binding mode, pose throughput over 60 s (target ≥25 fps), cue logs and audio delay. With uploads off, record five RDLs from the rack under default Deadlift; verify Straight-Leg / RDL, five reps, no floor corrections. Repeat from the floor and with a pinned conventional label; verify neither switches.
