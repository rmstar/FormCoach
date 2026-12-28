# Milestone `M_TRK2` — Spatial Pose Anchor Filter, Unified Walk-Off Window & Stop-Reason Logging

**Date:** 2026-12-28  
**Owner approval:** Approved in conversation (`"proceed with M_TRK2"` — keep `Auto-end set` as an independent persisted toggle; `4.5 s` / `120`-frame walk-off window; leave `VoiceCommandParser` homophone list untouched for now while logging matched transcripts).  
**Requirements:** `POSE-13`, `SEG-2`, `SEG-4`, `TRK-4`, Section 0 #3.  
**ADR impact:** None — preserves existing architecture (adds named thresholds and a spatial re-acquisition guard inside existing `:core` and `:app` boundaries).

## 1. Root cause & what was built

Replaying `set 167` (2026-12-27 20:32:15, `OVERHEAD_PRESS`) through the compiled `LiveCoachingSession` and `FilmingCueCalculator` reproduced both reported symptoms to the exact millisecond (`10,218 ms`, matching `cue_logs` row `1042`) — confirming the cutoff was **not** a ghost `"Coach, end set"` voice trigger:

1. Standing near the right edge (`x ≈ 0.55–0.77`) almost dead side-on, the near green 25 lb plate covered the lifter's face and near shoulder at the front rack (`3.58 s`), causing MediaPipe to drop the real skeleton at `3.62 s`.
2. Between `4.38 s` and `8.88 s`, MediaPipe hallucinated a 16–22 landmark skeleton on the rear-left rack upright and cable trolley (`x ≈ 0.13–0.28`, `y ≈ 0.40–0.73`) across 9 brief 1–3 frame bursts. `PoseGlitchFilter.glitchFrameIndices` dropped `0` of them because it requires tracked neighbors on both sides within `0.25 s`.
3. `LiveCoachingSession` closed a bogus `rep = 1` on the flickering upright at `8,218 ms` (speaking `"1"`), then after `31` frames without a tracked wrist/pose (`f=151..181`) hit the non-squat `30`-frame / `2.0 s` walk-off limit in `LiftStateMachine.checkAutoSetEndOnWalkOff` at `10,218 ms` (mid-rep 2 lockout), stopping recording and speaking `"Done."` (the same cue as voice `"Coach, end set"`).
4. Because the plate also touched the right edge (`x ≈ 0.99`, `PLATE_EDGE_CLIPPED`), the set fell back to count-only (`count_only_reps = 1`). `FilmingCueCalculator` rejected the real→fake jump (`3.58 → 4.38 s`) for drift, then picked the `4.38 → 6.52 s` gap whose endpoints were both on the fake upright (`drift ≈ 0`), drawing the yellow dashed box over the upright while ignoring `ai_lifter_box_json` (`0.56–0.96`).

### Changes
- **Named Settings thresholds (`core/.../config/Thresholds.kt`, Section 0 #3, under **Segmentation**):**
  - `segMaxPoseJumpToFrameWidth = 0.25` (normalized 2D torso jump threshold; `0.0` disables)
  - `segPoseReacquireHoldFrames = 6.0` (consecutive frames required to lock or re-acquire the anchor; `0.0` disables)
  - `segWalkOffIdleSec = 4.5` (`s`, uniform across all lifts)
  - `segWalkOffDropoutFrames = 120.0` (consecutive frames, uniform across all lifts)
  - `ModelAndAppSettings.autoEndSetEnabled: Boolean = true` (persisted via DataStore JSON; independent of `voiceCommandsEnabled`).
- **Spatial anchor filter (`core/.../pose/PoseGlitchFilter.kt`, `core/.../live/LiveCoachingSession.kt`):**
  - Added `PoseGlitchFilter.AnchorJumpFilter` using `relaxedTorsoCenter` (any visible hip, plus shoulder when visible, so side-on frames are supported) while keeping `glitchFrameIndices` and `dropGlitchFrames`'s reference-identity return on clean streams intact.
  - Wired into `PoseGlitchFilter.dropGlitchFrames` and `LiveCoachingSession.processFrame` (pre-smoothing only; raw `REC-4` frames remain untouched in `recordedFrames`).
- **Unified walk-off grace window (`core/.../state/LiftStateMachine.kt`):**
  - Replaced hardcoded `30` frames / `2.0 s` (non-squat) and `120` / `4.5 s` (squat) in `checkAutoSetEndFromIdle` and `checkAutoSetEndOnWalkOff` with `thresholds.segWalkOffDropoutFrames` and `thresholds.segWalkOffIdleSec`.
- **Filming-cue filtering (`core/.../overlay/FilmingCueCalculator.kt`, `app/.../ui/FormCoachApp.kt`):**
  - Passed `liftType` into `PoseGlitchFilter.dropGlitchFrames`.
  - Added optional `lifterBox: NormalizedBox? = null` (requiring `≥ 15%` candidate-box intersection with `ai_lifter_box_json` when present) and parsed `setEnt.aiLifterBoxJson` in `FormCoachApp.kt`.
- **Persisted toggle, distinct auto-stop cue & stop-reason logging (`CueLibrary.kt`, `FaultDisplayNames.kt`, `VoiceCommandController.kt`, `FormCoachViewModel.kt`, `FormCoachApp.kt`):**
  - Persisted `autoEndSetEnabled` via `onUpdateAppSettings` (reading `latestAppSettings.autoEndSetEnabled` in the live-frame collector, fixing the stale closure capture, and updating the setup subtitle to `~${walkOffSecLabel}s`).
  - Added `CueLibrary.RECORDING_AUTO_STOP_CUE = "Auto-stopped."` (pre-cached in `allCacheablePhrases()`, `CUE-9`) and `FaultDisplayNames.TITLES` labels for `SET_END_AUTO`, `SET_END_VOICE`, and `SET_END_MANUAL`.
  - Added `VoiceCommandSource.lastMatchedTranscript` (recording `transcript [partial|final #idx]` and `Log.i("FormCoachVoice", ...)`), plus `stopRecordingAndAnalyze` logging to `Log.i` and `cue_logs` (`set_end_marker`, `spoken = false` so non-developer `"Voice Cues During This Set"` stays uncluttered).

## 2. Compiled `set 167` replay

- **Before (`2e8b47a`):** `FilmingCue = LIFTER_LOST(4384..6517, box=(0.094, 0.397)–(0.305, 0.741))` on the rear-left rack upright; bogus `rep = 1` at `8,218 ms`; `SET_END` (`shouldStopRecording = true`) at `10,218 ms`.
- **After (`M_TRK2`):** `FilmingCue (no aiBox) = null`, `FilmingCue (with aiBox) = null`; `0` bogus reps; `everStopped = false` (`finalState = REP`, `finalReps = 0`).

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 499/499 passed in 66 classes (0 failures, 0 errors, 0 skipped; +3 new tests) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.67% (17,663/18,462), INSTRUCTION 92.04% (125,460/136,313), BRANCH 76.10% (10,560/13,876), COMPLEXITY 66.05% (6,381/9,661), METHOD 85.21% (2,887/3,388), CLASS 98.53% (336/341) |
| `:core:evalSavedSets` | PASS | 66/71 shown rep count; 0 regressions against baseline |
| `:app:testDebugUnitTest` | PASS | 266/266 passed in 35 classes (0 failures, 0 errors, 0 skipped; +1 new test) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,130,820 bytes (253.8 MiB), SHA-256 `68365517e2469d03…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Not run

- **`:app:connectedDebugAndroidTest` (full suite)** — not run (launches `MainActivity` against live Room DB/DataStore; skipped against the owner's personal device). Manual emulator command:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```
- **On-device install & live check** — not yet installed; `CueAudioEngine` will pre-synthesize `"Auto-stopped."` on next launch (`CUE-9`).

## 5. Known gaps & Section 19 items encountered

- `VoiceCommandParser`'s far-field homophone list and `VoiceCommandController`'s partial-result emission were intentionally left untouched in `M_TRK2` (with transcript logging added so any real future false trigger can be targeted directly).
- At live `~18 fps` pose throughput, `segWalkOffDropoutFrames = 120` takes `~6.7 s` (`4.0 s` at `30 fps`, so `segWalkOffIdleSec = 4.5 s` governs at `30 fps` and both are tunable in Settings).
- `set 167`'s untrimmed recording is `10.83 s` (stopped mid-rep 2), so rep 3 cannot be recovered; its `"What the camera saw"` yellow upright box disappears automatically once the new build renders the set.
