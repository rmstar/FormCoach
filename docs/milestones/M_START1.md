# Milestone M_START1 — The Start Clock (`CAM-5`, `REC-4`, `SEG-1`, `TRK-7`)

**Date:** 2026-12-18  
**Owner approval:** 2026-12-18, 10:23 AM ("2. approved" on the Build 2 plan posted at 10:15 AM).  
**Requirement IDs:** `CAM-5`, `REC-4`, `SEG-1`, `TRK-7`, Section 0 #3.

---

## 1. What was built

Three Start-clock faults identified from the Dec 17 gym test (`dec17_gym_report.md` §4) are fixed end-to-end across `:core` and `:app`:

### 1. Synchronous Start barrier for in-flight and buffered pre-Start frames (`CAM-5`, `SEG-1`, `TRK-7`)
- **Root cause:** Before `M_START1`, `CameraXFrameSource`'s `LIVE_STREAM` callback only dropped frames with `frameIndex < minRecordingFrameIndex` once `_isRecordingFlow.value` flipped `true` asynchronously inside `startRecording()`, and `FormCoachApp.kt`'s `SharedFlow(extraBufferCapacity = 8)` collector had no barrier check. A pre-Start framing frame stamped with the camera screen's age (~35–42 s) could therefore enter `LiveCoachingSession` right after Start, pinning `firstFrameMs` and start-posture timers (on Dec 17: 9:38 PM squat missed its first two reps live; 9:27 PM half-out-of-frame RDL never fired its `TRK-7` notice).
- **Core (`core/.../time/RecordingClockAligner.kt` — `RecordingStartClock`):** `armForRecordingStart()` atomically latches `minRecordingFrameIndex = frameCounter`, sets `recordingArmed = true`, and clears the presentation origin. `shouldEmitLiveResult(frameIndex, isVideoRecording)` immediately drops every frame with `frameIndex < minRecordingFrameIndex` as soon as `recordingArmed` is true — even before `VideoCapture` flips `_isRecordingFlow` to `true`.
- **App (`FrameSource.kt`, `FormCoachApp.kt`):** `CameraXFrameSource.prepareForRecordingStart()` returns the barrier `frameIndex` synchronously; `startRecordingNow()` stores it in `activeRecordingMinFrameIndex` before setting `isRecordingSessionActive = true`; and the `source.frameStream().collect` loop drops any buffered pre-Start frame via `shouldDropPreStartCameraFrame(isRecordingSessionActive, pf.frameIndex, activeRecordingMinFrameIndex)`.

### 2. Single presentation-clock origin reset (`CAM-5`)
- **Root cause:** `startRecordingNow()` called `camSrc.prepareForRecordingStart()` and then launched `camSrc.startRecording(outFile)` asynchronously, which called `prepareForRecordingStart()` a second time mid-stream.
- **Fix:** `CameraXFrameSource.startRecording()` calls `startClock.ensureArmedForRecordingStart()`, preserving the barrier and `t = 0` origin established on Start (while still arming cleanly if a caller invokes `startRecording()` directly).

### 3. Aligning saved body-tracking and live cue timestamps to video frame 0 (`CAM-5`, `REC-4`, Section 0 #3)
- **Root cause:** `ImageAnalysis` stamped `t = 0` on the first analysis frame after Start, ~180–340 ms before CameraX `VideoCapture` began writing MP4 frame 0. Across ~60 recordings since Nov 23, saved landmarks ran ~0.24 s ahead of the video (affecting playback overlay sync, phase-still instants, and plate-to-body alignment).
- **Named Settings threshold (`Thresholds.kt`):** `camMaxVideoStartOffsetMs: Double = 1500.0` (under `"Recording"`, unit `"ms"`, surfaced in the Threshold Editor; setting it to `0` disables alignment).
- **Core (`RecordingStartClock` & `RecordingClockAligner`):**
  - Captures `(firstRecordingPosePtsNs, firstRecordingPoseWallNs)` on the first post-Start frame, `onVideoEncoderStart(wallNowNs)` on `VideoRecordEvent.Start`, and refines frame 0's wall clock on the first `VideoRecordEvent.Status` with `recordedDurationNanos > 0` (`wallNowNs - recordedDurationNanos`).
  - `resolveVideoStartOffsetMs` uses sensor `firstPosePtsNs` when within `CLOCK_DOMAIN_MATCH_TOLERANCE_NS` (2 s) of `firstPoseWallNs` (`REALTIME`-domain devices such as Pixel 9), falling back to `firstPoseWallNs` vs `videoOriginWallNs` on `UNKNOWN`-domain devices, and accepts offsets strictly in `1L..camMaxVideoStartOffsetMs`.
  - `alignFrames`, `alignRecordedFrames`, `alignCueLogs`, and `alignLiveSummary` shift saved raw + smoothed landmarks and `cue_logs` backward by the measured offset in lockstep (dropping pre-video frames while never emptying a tiny stream).
- **App (`FrameSource.kt`, `FormCoachApp.kt`, `FormCoachViewModel.kt`):**
  - `CameraXFrameSource` hooks `VideoRecordEvent.Start`, `Status`, and `Finalize`, and keeps the measured offset readable after `stopRecordingAndAwaitFinalize`.
  - `FormCoachApp` hands off `finalizeAndReadVideoOffsetMs` (awaiting MP4 finalization first, then reading `camRef.measuredVideoStartOffsetMs(latestThresholds)`), and `FormCoachController.executeSetAnalysisFromLiveSummary` aligns `recordedFrames` and `cueLogs` before `OfflinePosePass.processRecordedSet`. Existing saved sets are never modified.

---

## 2. Verification & Mutation Check

- **Core tests (`RecordingClockAlignerTest`, 6 tests):** Start barrier and pre-`isVideoRecording` drop; single origin reset across `ensureArmedForRecordingStart()`; `VideoRecordEvent.Start` + `Status` offset refinement and post-stop retention; `REALTIME` vs `UNKNOWN`-domain fallback, bounds, and `camMaxVideoStartOffsetMs` Settings descriptor/override; lockstep shifting of raw/smoothed frames + cue logs + tiny-stream defensive clamp; fallback clock when `presentationNs <= 0`; direct reproducers of Dec 17 9:38 PM squat stale-frame rep loss and 9:27 PM half-out-of-frame RDL `TRK-7` silence.
- **App Robolectric tests (`StartClockBarrierRobolectricTest`, 3 tests):** real `CameraXFrameSource` Start barrier + single reset + encoder offset + Settings disable; real `MutableSharedFlow(extraBufferCapacity = 8)` + `shouldDropPreStartCameraFrame` dropping 35 s buffered pre-Start frames so all 3 live squat reps count; end-to-end `FormCoachController.startBackgroundLiveSetAnalysis` & `executeSetAnalysisFromLiveSummary` verifying finalize-before-offset ordering, exact 240 ms shift on persisted `LandmarkStreamFile`, rep bottom timestamps, and Room `cue_logs`, Settings `0.0` disable, and untouched historical sets.
- **Mutation check (`scratch/m_start1/mutate.py`, `scratch/m_start1/mutation_summary.txt`):** **`16/16`** non-equivalent deliberate breaks caught across `RecordingClockAligner.kt` (M1–M9), `FrameSource.kt` (M10–M12), `FormCoachApp.kt` (M13), and `FormCoachViewModel.kt` (M14–M16), with SHA-256 byte-identical restore verified. (During the first run, M7 caught a missing `smoothedFrame.timestampMs` lockstep assertion in `RecordingClockAlignerTest`; after tightening the assertion, all 16/16 were caught.)

---

## 3. Section 15.2 Gate Results

All eight gates run together with `--rerun-tasks` (`BUILD SUCCESSFUL in 2m 43s`, `61 actionable tasks: 61 executed`; log `scratch/m_start1/gates.log`):

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | **PASS** | **404/404** passed in 52 classes (0 failures, 0 errors, 0 skipped; +6 new vs `M_CNT1`'s 398) |
| `:core:jacocoTestCoverageVerification` + report | **PASS** | **LINE 94.95%** (15,520/16,346), INSTRUCTION 91.40% (110,696/121,110), BRANCH 73.68% (8,776/11,911), COMPLEXITY 63.35% (5,312/8,385), METHOD 84.38% (2,529/2,997), CLASS 99.04% (310/313) |
| `:core:evalSavedSets` | **PASS** | **No regressions** against `v6` baseline (`74` sets / `71` scored; shown rep count **65/71**) |
| `:app:testDebugUnitTest` | **PASS** | **219/219** passed in 28 classes (0 failures, 0 errors, 0 skipped; +3 new vs `M_CNT1`'s 216) |
| `:app:assembleDebug` | **PASS** | `app-debug.apk` **263,029,709 bytes (250.8 MiB)**, SHA-256 `d67cb3ae8d1cd9681481d5b231cdcb67ae4dc180deec75e9ffecfa9ce5042011` (copied to `scratch/m_start1/app-debug-m_start1.apk`) |
| `:app:verify16KbAlignment` | **PASS** | 7/7 `arm64-v8a` `.so` libraries stored uncompressed, `PT_LOAD p_align=0x4000` |
| `:app:checkNoAgplDependencies` | **PASS** | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | **PASS** | 0 real media files in git |

---

## 4. Known gaps & Not run

### Known gaps
1. **Live cues spoken *during* the set still run on the pose clock (`t_pose`).** Alignment to MP4 frame 0 (`t_video`) happens at set end after `VideoCapture` finalizes, because the encoder start time is only known once `VideoRecordEvent.Start`/`Status` arrive. Both `recordedFrames` and `cue_logs` are shifted together so persisted timestamps and `CUE-10` matching stay in lockstep.
2. **Existing saved sets keep their original timestamps.** `M_START1` aligns new recordings only; the ~60 historical sets recorded before `M_START1` are untouched.
3. **Encoder `Status` delivery jitter:** `VideoRecordEvent.Status` is delivered on `MainExecutor`; if the main thread is briefly stalled when the first `Status` fires, the refined offset can be slightly overstated by that UI-thread stall (typically <16 ms, bounded by `camMaxVideoStartOffsetMs`).

### Not run (manual steps)
1. **On-device live recording check on Pixel 9 (`M_START1` is installed; awaits next recorded gym set):**
   - Leave the camera preview open for ~30 s before tapping **Start** (or saying `"Coach, start"`) and record one short set.
   - Verify in `logcat`: `M_START1: aligning live landmarks and cues by <N>ms to recorded video start` (expected ~150–350 ms on Pixel 9), verify the saved `landmarks_*.json` starts cleanly near `0 ms` with no 30 s stale first frame, and verify the skeleton overlay aligns tightly with the video playback on the Video tab.
2. **`:app:connectedDebugAndroidTest`** — not run. Manual command when the Pixel 9 is connected and unlocked:
   ```bash
   ./gradlew :app:connectedDebugAndroidTest
   ```

---

## 5. Open PRD Section 19 items encountered

- **Section 19 #1 (real-gym calibration & eval growth):** real-device verification of the `VideoRecordEvent.Status` offset accuracy on Pixel 9 awaits the next recorded gym set after install.

---

## 6. Pixel 9 install (2026-12-18)

Owner approved installing `M_START1` on 2026-12-18 at 11:33 AM.

- **Install:** `adb install --no-streaming -r scratch/m_start1/app-debug-m_start1.apk` (SHA-256 `d67cb3ae8d1cd9681481d5b231cdcb67ae4dc180deec75e9ffecfa9ce5042011`) onto Pixel 9 (`4B080DLAQ001CS`, `lastUpdateTime=2026-12-18 11:34:31`). Pre-install backup `scratch/m_start1/phone_before_install` (0 diffs vs `scratch/m_cnt1/phone_after_repairs`), cold launch for 8 s with 0 crash lines, force-stopped cleanly, post-install backup `scratch/m_start1/phone_after_install`.
- **Post-install diff:** 134 sets, 279 reviews, 639 files in `files/sets` (0 added, 0 removed), DataStore settings byte-identical (`52,765` bytes). Only `set 139` (switched from `PLATE_TRACKED` → `MEASURED` earlier today) ran its one-time startup landmark check (`reconcileAndRepairRealWorkoutHistoryLocked`), keeping all 6 reps, speeds, ROMs, faults, `analysis_source = MEASURED`, and `analysis_reason = PLATE_COUNT_DIFFERS` identical (`trimmed_end` `28969 → 28900`). Live recording check awaits the next gym workout.
