# M_AUDIO1 — Keep previous summaries out of the next workout

Owner authorized the five milestones in order on Dec 22, 2026. No database migration, phone install or historical data rewrite in this build.

**Requirements:** GEM-7, GEM-17, CUE-1, CUE-7, CUE-10, ASK-5

On Dec 22 the 5:05 PM squat summary was likely ready about 0.34 s after a cue on the 5:10 PM set. The old shared camera/review flag allowed it to speak. Review ownership now changes synchronously on navigation and on new requests, including while CameraX finalization is pending. An older callback, failure or asynchronous load cannot take over. Android summary cancellation and initialization are serialized. Live cue audio is independent. The timing is estimated from stored latencies, not a recording of the interruption.

## Verification

Delayed finalization, late online and fallback completion, navigation and existing same-set playback; silent mode and explicit replay. After the full run, a test-only addition exercises the actual AndroidSummarySpeaker with Robolectric’s delayed TextToSpeech initialization and stop. All six overlap tests passed separately, including that extra case.

Mutation checks: 5/5 caught by assertions, byte-identical restore=True. All eight local gates passed with `--rerun-tasks --no-daemon` in 3m 54s:

| Gate | Result |
|---|---|
| `:core:test` | 428/428 |
| `:core:jacocoTestReport` + `:core:jacocoTestCoverageVerification` | LINE 15869/16702 (95.01%) |
| `:core:evalSavedSets` | v6 65/71 shown counts correct, zero regressions. Dec 22 recordings checked separately; not in v6. |
| `:app:testDebugUnitTest` | 251/251, including Robolectric |
| `:app:assembleDebug` | 263,177,165 bytes, SHA-256 `9ea0c443ae3da7e608cd0ef3c4ef76620768eb08f3171b6314506afd9cea8418` |
| `:app:verify16KbAlignment` | Pass, 7 arm64 libraries |
| `:app:checkNoAgplDependencies` | Pass |
| `:app:checkNoRealMediaInRepo` | Pass |

Synthetic 5 s video, Carbon at 8 fps, one request capped at 4,096 output tokens; valid=True. Tokens: 18298 in, 623 out, 0 thinking, 0 cached. 98769 ms. Estimated $0.08565. No personal media sent.

## Not run / Section 19

Section 19: the service check validates transport only. The real device audio route and overlap timing still need a workout check.

- The connected emulator is unauthorized. Authorize a test emulator, disconnect personal devices, confirm only that emulator in `adb devices`, run `./gradlew :app:connectedDebugAndroidTest` and verify `FormCoachEmulatorEndToEndTest`.
- No physical workout, hardware fps, thermal or real cue latency measured. After backing up a test Pixel, install the verified build with `adb -s <serial> install --no-streaming -r <apk>`. Settings → Self-Test → Run Full 8-Point Self-Test (key validation calls the API). Record binding mode, pose throughput over 60 s (target ≥25 fps), cue logs and audio delay. End one set, start another before the first report returns, and verify only current cues play. Afterward open both reviews and manually replay each summary.
