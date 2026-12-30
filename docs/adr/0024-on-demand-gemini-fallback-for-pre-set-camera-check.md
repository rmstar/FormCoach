# ADR 24: On-Demand Single-Frame Gemini Fallback for Pre-Set Camera Check

Date: 2026-12-30

## Context

Under [ADR 1](./0001-hybrid-on-device-live-and-cloud-post-set-architecture.md) and [ADR 5](./0005-mediapipe-pose-landmarker-as-on-device-pose-backend.md), the live coaching loop (`L1`) and the pre-set `"Coach, check camera"` command (`TRK-1..3`) run strictly on-device via MediaPipe Pose Landmarker (`pose_landmarker_full.task`, upright uncropped `960×1280` frames, `0.50` detection/presence/tracking confidence).

Real-gym flat bench press sets recorded on 2026-12-29 (sets `173`/`175`, `174`, `176`, 225 lb) and an earlier pure-side squat (set `160`, 2026-12-25) exposed a systematic blind spot in MediaPipe BlazePose's head/face-anchored stage-1 detector when the lifter is clearly visible to a human:

1. **Flat-bench arch hides the head/face:** On set `174`, MediaPipe returned `0/397` raw poses during `2–18 s` while the lifter was lying flat and arched with their face tucked behind their chest, then jumped immediately to `23/29` raw poses (`20–22 s`, `nose` visibility `1.00`) the moment the lifter lifted their head after re-racking. Across the 3 sets, MediaPipe returned `0` poses on 61–94% of raw frames (`M_TRK2`'s `AnchorJumpFilter` dropped only `4`, `1`, and `0` frames, and a standing OHP set 10 minutes later tracked at `99.7%`).
2. **Blunt `NO_LIFTER` wording breaks the pre-set check:** `TrackingCheck.evaluateBeforeSet` returns `NO_LIFTER` (`"I can't see you. Step into the picture."`) whenever pose detection falls below `frmTrackingCheckMinSeenFraction` (`0.80`) over the last `2.0 s`. While lying under a loaded bar, the lifter could not tell whether the frame was actually empty, whether the phone was straight-on with edge-on plates (set `176`, where plate tracking also failed), or whether post-set review would still work.
3. **Why an on-device rotated/cropped retry is insufficient:** Post-set analysis already attempts a cropped, `0.35`-confidence, `±90°`-rotated pass (`OfflinePosePass.recoverHorizontalBenchVideoOffline`). Running a second `PoseLandmarker` instance on the camera screen adds RAM and complexity, raises rack-upright false-positive risk, and still fails when the body is already vertical/foreshortened with a completely hidden head (e.g., straight-on foot-end bench `set 176` or plate-occluded side squat `set 160`).
4. **Different latency budget from live reps:** Unlike `L1` mid-rep cues (`≤ 300 ms`), `"Coach, check camera"` is triggered on demand *before* a set while the lifter is setting up (`0–2` times per lift; never listened for during a set). Waiting `~2.5–4.5 s` once after a `NO_LIFTER` verdict is acceptable when the user receives immediate spoken confirmation and the request cancels if recording starts.

Competing quality attributes are framing accuracy across occluded/horizontal poses, steady-state 30 fps live throughput, pre-set latency, incremental cloud cost, offline resilience, and truthfulness (`CUE-7` — never claiming live tracking works when MediaPipe returned `NO_LIFTER`).

Before finalizing the default model, we ran the compiled `CameraCheckContract` payload (`MEDIA_RESOLUTION_MEDIUM`, `ThinkingLevel.LOW`, `cacheControl.mode = OFF`, `≤ 768 px` JPEG `~43–52 KB`) live against both candidate models on the 3 Dec 29 bench stills plus a blank frame (`$0.04055` total spend, 8/8 HTTP 200, 8/8 valid JSON):

| Model | `lifter_visible` (3 bench + 1 blank) | Caught `s173` `HEAD_HIDDEN` | Caught `s176` `TOO_STRAIGHT_ON` | Latency (median / range) | Prompt tokens | Avg cost / call |
|---|---:|---|---|---|---:|---:|
| `gemini-helium` | 4/4 | Yes | Yes | 3,787 ms (2,410–4,623 ms) | 1,547 | `$0.0051` |
| `gemini-4-hydrogen` | 4/4 | No (`NONE`) | Yes | 3,426 ms (2,628–3,598 ms) | 1,547 | `$0.0050` |

## Decision

We will extend (without superseding) [ADR 1](./0001-hybrid-on-device-live-and-cloud-post-set-architecture.md) and [ADR 5](./0005-mediapipe-pose-landmarker-as-on-device-pose-backend.md) with an **on-demand, single-frame Gemini visual fallback** for pre-set `"Coach, check camera"`, gated strictly to `TrackingCheckVerdict.NO_LIFTER` and governed by named Settings controls:

1. **Keep the on-device fast path and mid-set `TRK-7` strictly local:** When `TrackingCheck.evaluateBeforeSet` returns `GOOD`, `BAD_ANGLE`, `TOO_SMALL`, `PARTS_HIDDEN`, or `NOT_ENOUGH_FRAMES`, `"Coach, check camera"` answers immediately with zero network call and zero cost. The mid-set `TRK-7` start-not-found notice remains synchronous, strictly on-device, and unchanged.
2. **Gate fallback to `NO_LIFTER` only, matching `Ask AI` network rules:** `CameraCheckContract.shouldRunCloudFallback` enables the fallback only when `localVerdict == NO_LIFTER`, `frmCloudCameraCheckEnabled >= 0.5` (default `1.0`), a usable API key is present, `uploadPolicy != UploadPolicy.NEVER`, and `network.hasInternet` is true. Because a single `≤ 768 px` JPEG is `~43–52 KB` (comparable to an `Ask AI` request rather than a multi-MB video upload), `WIFI_ONLY` does not block it while `NEVER` strictly blocks it.
3. **Zero-overhead one-shot snapshot capture:** `MediaPipePoseDetector.captureNextOrientedBitmap` (exposed via `FrameSource.captureLatestFrameBitmap`, defaulting to `null` for `TEST-1` file sources) polls an `AtomicReference<CompletableDeferred<Bitmap?>?>` inside `detectFromImageProxy`—a single volatile null read on normal frames—and copies the next already-oriented frame only when requested, scaling to `≤ frmCameraCheckMaxEdgePx` (default `768 px`) and JPEG-encoding at quality `85` on `Dispatchers.IO`.
4. **Structured, cache-write-opted-out contract (`CameraCheckContract`):** Requests use `MEDIA_RESOLUTION_MEDIUM`, `ThinkingLevel.LOW`, strict `responseSchema` (`lifter_visible`, `angle_assessment`, `framing_issue`, `post_set_review_usable`, `plate_visible`, `blocking_detail`, `spoken_adjustment`), and `cacheControl.mode = OFF` (`GEM-19`, [ADR 12](./0012-single-copy-system-prompt-and-cache-write-opt-out.md)).
5. **Helium primary with Hydrogen fallback inside a single timeout budget:** `ModelAndAppSettings.cameraCheckModelId` defaults to `"gemini-helium"` (matching [ADR 16](./0016-promote-gemini-helium-as-default-debrief-model.md) and catching `s173`'s `HEAD_HIDDEN` in the live smoke test), falling back to `plateLocatorModelId` (default `"gemini-4-hydrogen"`) and `debriefModelId` (deduplicated) within the shared `frmCameraCheckTimeoutSec` (default `10.0 s`) budget, using one cancellable OkHttp call per model (no multi-attempt sleep retries).
6. **Deterministic `CUE-7` formatting and immediate cancellation:** `FramingAndActiveSetScreen` immediately speaks and displays pre-cached `"Checking camera..."`, cancels the active coroutine and OkHttp call if recording or a start countdown begins, the user re-triggers the check, or the screen disposes (guarded by a monotonic nonce), and formats responses deterministically: confirmed `lifter_visible == false` speaks `"I can't see you. Step into the picture."`; `lifter_visible == true` explicitly states that live tracking cannot lock on (never returning `TrackingCheck.GOOD_MESSAGE`, stripping any model claim that live tracking works, and keeping the pill amber) alongside whether post-set review can still work and one concise adjustment.
7. **Honest offline/failure fallback and updated bench guide:** When the online fallback cannot run, returns `null`, times out, or fails on all candidate models, `"Coach, check camera"` speaks `TrackingCheck.beforeSetOfflineNoLifterMessage(liftType)` (pointing bench lifters closer and slightly higher at ~45° so their head stays visible, rather than falsely telling them to step into the picture). `FramingEvaluator`'s bench setup guide is updated to `1.5–2.5 m` (~38–50% of frame height, aligned with `FRG-6`) and *"Slightly above bench-pad height"*.
8. **Transparent usage accounting (`GEM-8`):** Every Gemini call returning prompt token usage is recorded in `UsageLedgerEntry` under `mode = "camera_check"`, `trigger = "camera_check"`, `setId = 0L`, `sessionId = 0L`, displayed in `UsageScreen` as `"Pre-set"`.

## Status

Accepted

## Consequences

- **Positive — accurate pre-set feedback when MediaPipe drops out:** Lifters lying flat on a bench or partially hidden behind plates receive an honest, visually grounded answer distinguishing empty frames, straight-on angles, and hidden heads from usable framing where post-set review still works.
- **Positive — zero impact on live 30 fps path or successful checks:** Normal `ImageAnalysis` frames incur only a single volatile null read; checks where MediaPipe locks on remain instant and free; mid-set `TRK-7` and `L1` live coaching remain 100% on-device.
- **Positive — safe under live set start:** Cancelling the coroutine and underlying OkHttp call on recording start/countdown prevents stale pre-set speech during a lift.
- **Positive — graceful offline behavior:** In airplane mode or `UploadPolicy.NEVER`, the check immediately gives an honest lift-aware message with zero hang or error.
- **Negative — incremental latency and small cost on `NO_LIFTER` checks:** Triggered fallback calls add roughly `2.4–4.6 s` (up to `10 s` cap on fallback) and `~$0.005` per call when MediaPipe fails to detect the lifter.
- **Negative — minor single-frame advisory imperfections:** Because Gemini sees only one still frame, it can occasionally rate an angled plate as `plate_visible = true` even when downstream plate tracking struggles (observed on `s176_2s`), or suggest slight horizontal tweaks alongside the primary vertical/height fix (observed on `s173_175_2s`).
- **Negative — does not improve live pose tracking itself:** This decision repairs the pre-set `"Coach, check camera"` check without changing MediaPipe's live detection threshold; live cues on occluded flat-bench angles remain unavailable until the camera position reveals the head or a future on-device pose/classifier upgrade lands ([ADR 15](./0015-four-stage-roadmap-to-distilled-on-device-form-review.md)).
- **Operational — clean Settings & test seams:** `cameraCheckModelId`, `frmCloudCameraCheckEnabled`, `frmCameraCheckTimeoutSec`, and `frmCameraCheckMaxEdgePx` are exposed in Settings, and `GeminiClient.checkCameraFraming` is implemented across `RealGeminiClient`, `RecordingGeminiClient`, and `FakeGeminiClient` (`TEST-3`).

## References

- PRD requirements: `TRK-1`, `TRK-2`, `TRK-3`, `TRK-5`, `FRM-2`, `FRG-5`, `FRG-6`, `GEM-8`, `GEM-19`, `CUE-7`, `TEST-1`, `TEST-3`, Section 0 #3/#6 (`docs/PRD.md`)
- Related ADRs: [ADR 1](./0001-hybrid-on-device-live-and-cloud-post-set-architecture.md), [ADR 5](./0005-mediapipe-pose-landmarker-as-on-device-pose-backend.md), [ADR 12](./0012-single-copy-system-prompt-and-cache-write-opt-out.md), [ADR 16](./0016-promote-gemini-helium-as-default-debrief-model.md), [ADR 18](./0018-online-gemini-visual-plate-sizing-on-dfine-box.md)
- Implementation: `core/.../gemini/CameraCheckContract.kt`, `core/.../config/Thresholds.kt`, `core/.../pose/TrackingCheck.kt`, `core/.../pose/FramingEvaluator.kt`, `core/.../cues/CueLibrary.kt`, `app/.../pipeline/MediaPipePoseDetector.kt`, `app/.../pipeline/FrameSource.kt`, `app/.../gemini/GeminiClient.kt`, `app/.../ui/FormCoachViewModel.kt`, `app/.../ui/FormCoachApp.kt`, `app/.../ui/UsageScreen.kt`
- Milestone record: [M_TRK3](../milestones/M_TRK3.md)
