# Milestone `M_TRK3` — On-Demand Gemini Visual Fallback for `"Coach, check camera"`

**Date:** 2026-12-30  
**Owner approval:** Approved in conversation ("Approve defaults", plus "also, can't we use Helium instead of Hydrogen?").  
**Requirements:** `TRK-1`, `TRK-2`, `TRK-3`, `TRK-5`, `FRM-2`, `FRG-5`, `GEM-8`, `GEM-19`, `CUE-7`, `TEST-1`, `TEST-3`, Section 0 #3 & #6.  
**ADR impact:** Added [ADR 24](../adr/0024-on-demand-gemini-fallback-for-pre-set-camera-check.md) (extending, without superseding, [ADR 1](../adr/0001-hybrid-on-device-live-and-cloud-post-set-architecture.md) and [ADR 5](../adr/0005-mediapipe-pose-landmarker-as-on-device-pose-backend.md)); updated [docs/adr/README.md](../adr/README.md).

## 1. Evidence & what was built

Investigating the Dec 29, 2026 flat bench press sets (`173`/`175`, `174`, `176`, 225 lb) confirmed that neither the camera/pose pipeline (`MediaPipePoseDetector.kt` and `pose_landmarker_{full,lite}.task` last changed 2026-11-22 in `572e248`; `FrameSource.kt` unchanged since `50659fc`) nor `M_TRK2`'s `AnchorJumpFilter` (which dropped only `4`, `1`, and `0` frames) regressed. Instead, MediaPipe BlazePose returned `numPosesDetected == 0` on 61–94% of raw frames (`set 174`: `0/397` raw poses during `2–18 s` while flat and arched with the face hidden behind the chest, jumping to `23/29` at `20–22 s` once the lifter lifted their head; standing OHP `set 177` 10 minutes later tracked at `99.7%`). On `"Coach, check camera"`, `TrackingCheck.evaluateBeforeSet` returned `NO_LIFTER` (`"I can't see you. Step into the picture."`), leaving the lifter unable to distinguish an empty frame from a flat-bench arch or straight-on angle (`set 176`).

**Code & doc changes (by requirement):**

- **`core/.../gemini/CameraCheckContract.kt` (`TRK-1..3`, `GEM-19`, `CUE-7`, `TEST-3`, ADR 24):**
  - Added `CameraAngleAssessment`, `CameraFramingIssue`, `CameraCheckRequest`, `CameraCheckResult`, `CameraCheckResponse`, and `CameraCheckContract`.
  - Named constants: `MEDIA_RESOLUTION = MediaResolution.MEDIUM`, `THINKING_LEVEL = ThinkingLevel.LOW`, `JPEG_QUALITY = 85`, `SNAPSHOT_CAPTURE_TIMEOUT_MS = 1_000L`, `LEDGER_MODE = "camera_check"`, `CHECKING_MESSAGE = "Checking camera..."`.
  - `buildRequestPayload`: single inline JPEG part with explicit `mediaResolution`, lift-aware framing prompt, `ThinkingLevel.LOW`, `responseMimeType = "application/json"`, strict 7-field `responseSchema`, and `cacheControl.mode = OFF` (`GEM-19`, [ADR 12](../adr/0012-single-copy-system-prompt-and-cache-write-opt-out.md)).
  - `parseEnvelopeReply` / `parseCandidateJson`: extracts `UsageMetadata` (including `thoughtsTokenCount` and `cachedContentTokenCount`), skips `thought == true` parts, enforces strict non-string booleans and enum values, strips markdown, and collapses whitespace.
  - `shouldRunCloudFallback`: gated strictly to `TrackingCheckVerdict.NO_LIFTER`, `frmCloudCameraCheckEnabled >= 0.5`, usable API key, `uploadPolicy != UploadPolicy.NEVER` (matching `Ask AI` text policy for a `~43–52 KB` JPEG), and `hasInternet`.
  - `candidateModels`: ordered, deduplicated chain defaulting to `gemini-helium` → `gemini-4-hydrogen` (via `cameraCheckModelId`, `plateLocatorModelId`, `debriefModelId`).
  - `formatSpokenResult`: deterministic `CUE-7` formatting — never returns `TrackingCheck.GOOD_MESSAGE` or claims live tracking succeeded (strips matching model claims); confirmed `lifter_visible = false` returns `TrackingCheck.NO_LIFTER_MESSAGE`; usable/unusable frames state live tracking cannot lock on and whether post-set review can still work, appending one concise adjustment and (on straight-on bench without visible plates) `BENCH_STRAIGHT_ON_PLATE_NOTE`.
- **`core/.../config/Thresholds.kt` (`TRK-5`, Section 0 #3/#6):**
  - Added `ModelAndAppSettings.cameraCheckModelId = DEFAULT_CAMERA_CHECK_MODEL_ID` (`"gemini-helium"`).
  - Added named `Framing` thresholds in `ReviewOverlayThresholds` / `ThresholdConfig` (`toMap`, forwarding properties, `fromMap`, `DESCRIPTORS`): `frmCloudCameraCheckEnabled = 1.0`, `frmCameraCheckTimeoutSec = 10.0` (`s`), `frmCameraCheckMaxEdgePx = 768.0` (`px`, extended `DESCRIPTORS` unit rule to match `Px` alongside `Pixels`).
- **`core/.../pose/TrackingCheck.kt` (`TRK-2`, `TRK-3`, `CUE-7`):**
  - Added `CHECKING_MESSAGE`, `BENCH_OFFLINE_NO_LIFTER_MESSAGE`, `GENERIC_OFFLINE_NO_LIFTER_MESSAGE`, and `beforeSetOfflineNoLifterMessage(liftType)` for pre-set offline/error/timeout fallback. Preserved `NO_LIFTER_MESSAGE` and `evaluateBeforeSet` unchanged so `TRK-7` stays strictly on-device and unchanged.
- **`core/.../pose/FramingEvaluator.kt` (`FRM-2`, `FRG-5`):**
  - Updated `BENCH_PRESS` setup guide to `1.5–2.5 m` (~38–50% of frame height, aligned with `FRG-6`) and *"Slightly above bench-pad height (angled slightly down so your head stays visible)"*.
- **`core/.../cues/CueLibrary.kt` (`TRK-3`):**
  - Added `CAMERA_CHECK_CHECKING_CUE = "Checking camera..."` to `allCacheablePhrases()`.
- **`app/.../pipeline/MediaPipePoseDetector.kt` & `FrameSource.kt` (`TRK-2`, `TEST-1`):**
  - Added `captureNextOrientedBitmap(timeoutMs)` using an `AtomicReference<CompletableDeferred<Bitmap?>?>` (single volatile null read on normal frames; copies the already-oriented frame only on demand; clears cleanly on timeout or `close()`).
  - Added default `FrameSource.captureLatestFrameBitmap(timeoutMs): Bitmap? = null` (`FileFrameSource` inherits `null`) and overrode it on `CameraXFrameSource`.
- **`app/.../gemini/GeminiClient.kt` (`TRK-2`, `TEST-3`, `SEC-1`):**
  - Added `checkCameraFraming(request)` across `GeminiClient`, `RealGeminiClient` (single cancellable OkHttp call via `suspendCancellableCoroutine` + `call.cancel()`, `x-goog-api-key` header, bounded `callTimeout`/`readTimeout`, no sleep retries), `RecordingGeminiClient`, and `FakeGeminiClient`.
- **`app/.../ui/FormCoachViewModel.kt`, `FormCoachApp.kt`, `UsageScreen.kt` (`TRK-1..3`, `TRK-5`, `GEM-8`):**
  - Added `FormCoachController.canRunCloudCameraCheck`, `runCloudCameraCheck` (scales JPEG `≤ frmCameraCheckMaxEdgePx` on `Dispatchers.IO`, walks `candidateModels` inside a single `withTimeoutOrNull` budget, records `UsageLedgerEntry` under `mode = "camera_check"`, `trigger = "camera_check"`, `setId = 0L`, `sessionId = 0L` inside `NonCancellable` when tokens were billed, falls back to `beforeSetOfflineNoLifterMessage`), and `encodeCameraCheckJpeg`.
  - Updated `FramingAndActiveSetScreen.runSpokenTrackingCheck` to keep all non-`NO_LIFTER` verdicts instant/local, immediately speak/show `"Checking camera..."` when cloud fallback is eligible (keeping pill amber and preventing the 8 s auto-clear from erasing `"Checking camera..."` mid-flight), and cancel the coroutine + bump `trackingCheckNonce` on recording start, countdown start (voice and shutter), re-trigger, or screen dispose.
  - Added `Camera Check Model ID (Cloud fallback)` text field (`input_camera_check_model_id`) in `SettingsScreen`.
  - Updated `UsageScreen` to label `setId <= 0L` entries as `"Pre-set"` instead of `"Set #0"`.
- **Docs:** Updated [docs/PRD.md](../PRD.md) (`TRK-2`, `TRK-5`), [docs/TRACEABILITY.md](../TRACEABILITY.md), [docs/adr/README.md](../adr/README.md), and created [ADR 24](../adr/0024-on-demand-gemini-fallback-for-pre-set-camera-check.md).

## 2. Live Gemini smoke test (2026-12-30, `$0.05` cap)

Ran the exact compiled `CameraCheckContract.buildRequestPayload` / `parseEnvelopeReply` / `formatSpokenResult` against `https://generativelanguage.googleapis.com/v1beta` on the 3 Dec 29 flat-bench stills scaled to `≤ 768 px` (`43–52 KB`) plus a blank `432×768` dark frame (`2.1 KB`). Total spend: **`$0.04055`** (8/8 HTTP 200, 8/8 valid JSON, 8/8 `lifter_visible`).

| Model | Frame | Latency | Tokens (`in / out / thought`) | Cost | Verdict |
|---|---|---:|---|---:|---|
| `gemini-helium` | `s173_175_2s_768.jpg` | 3,565 ms | `1,547 / 123 / 0` | `$0.00324` | `visible=true, GOOD, HEAD_HIDDEN, usable=true, plate=true` |
| `gemini-helium` | `s174_2s_768.jpg` | 4,623 ms | `1,547 / 96 / 325` | `$0.00548` | `visible=true, GOOD, HEAD_HIDDEN, usable=true, plate=true` |
| `gemini-helium` | `s176_2s_768.jpg` | 4,008 ms | `1,547 / 127 / 573` | `$0.00757` | `visible=true, TOO_STRAIGHT_ON, HEAD_HIDDEN, usable=true, plate=true` |
| `gemini-helium` | `blank_768.jpg` | 2,410 ms | `1,547 / 96 / 156` | `$0.00421` | `visible=false` → `"I can't see you. Step into the picture."` |
| `gemini-4-hydrogen` | `s173_175_2s_768.jpg` | 3,598 ms | `1,547 / 84 / 283` | `$0.00507` | `visible=true, GOOD, NONE, usable=true, plate=true` |
| `gemini-4-hydrogen` | `s174_2s_768.jpg` | 2,628 ms | `1,547 / 114 / 291` | `$0.00536` | `visible=true, GOOD, HEAD_HIDDEN, usable=true, plate=true` |
| `gemini-4-hydrogen` | `s176_2s_768.jpg` | 3,320 ms | `1,547 / 113 / 250` | `$0.00504` | `visible=true, TOO_STRAIGHT_ON, HEAD_HIDDEN, usable=true, plate=true` |
| `gemini-4-hydrogen` | `blank_768.jpg` | 3,532 ms | `1,547 / 84 / 217` | `$0.00458` | `visible=false` → `"I can't see you. Step into the picture."` |

- `gemini-helium` summary: median **3,787 ms** (2,410–4,623 ms), avg **`$0.0051`/call** (`$0.02050` total), caught `HEAD_HIDDEN` on `s173_175_2s`.
- `gemini-4-hydrogen` summary: median **3,426 ms** (2,628–3,598 ms), avg **`$0.0050`/call** (`$0.02005` total), returned `NONE` on `s173_175_2s`.

## 3. Tests added

- **`CameraCheckContractTest.kt` (8 core tests):** golden payload (`MEDIUM` resolution, `LOW` thinking, 7 required schema fields, `cacheControl: OFF`), per-lift prompts, envelope/thought parsing & sanitization & usage extraction, malformed/empty/missing-field/string-boolean/invalid-enum/truncated rejection, `formatSpokenResult` `CUE-7` guardrails (empty frame, stripped live-tracking claim, bench straight-on plate note without duplication, unusable occluded detail, angle/issue fallbacks), `shouldRunCloudFallback` gating matrix (`NO_LIFTER` only, `WIFI_ONLY`, disabled, missing key, `NEVER`, offline), `candidateModels` ordering/dedup, clamping, and `CameraCheckRequest` byte equality.
- **`TrackingCheckTest.kt` (+1 core test):** `beforeSetOfflineNoLifterMessage` wording, `CueLibrary` cache inclusion for `"Checking camera..."`, `DESCRIPTORS` & round-trip for the 3 new `Framing` thresholds, updated bench guide, and `cameraCheckModelId` default / backward-compatible JSON deserialization.
- **`CameraCheckFallbackRobolectricTest.kt` (7 app tests):** on-device `GOOD` skips Gemini; `NO_LIFTER` bench on `WIFI_ONLY` + cellular calls `gemini-helium`, scales JPEG `≤ 768 px`, speaks `"Checking camera..."` then formatted result, and records `UsageLedgerEntry` (`mode = "camera_check"`, `setId = 0L`); `gemini-helium` → `gemini-4-hydrogen` fallback + confirmed empty frame; offline / `UploadPolicy.NEVER` / disabled toggle / `null` snapshot / HTTP error on all models / timeout / missing API key on `RealGeminiClient` / `RecordingGeminiClient` delegation; cancellation on recording start (no stale reply); `UsageScreen` `"Pre-set"` label; `FileFrameSource` null snapshot, `MediaPipePoseDetector` snapshot timeout, and cancellation on voice `"Coach, start"` countdown.

## 4. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 522/522 passed across 70 classes (0 failures, 0 errors, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + `:core:jacocoTestReport` | PASS | LINE 95.51% (19,522/20,439), INSTRUCTION 91.79% (139,662/152,148), BRANCH 76.03% (11,781/15,496), COMPLEXITY 66.24% (7,137/10,774), METHOD 84.05% (3,335/3,968), CLASS 98.25% (392/399) |
| `:core:evalSavedSets` | PASS | 66/71 shown rep count; 0 regressions against baseline |
| `:app:testDebugUnitTest` | PASS | 293/293 passed across 40 classes (0 failures, 0 errors, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,178,994 bytes (253.8 MiB), SHA-256 `7a5c403f4a36b0c41a31d0b6ccad59320e87a12fa05ea39585c8c1a4d61c4b33` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed (`stored=true`) at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |
| Live Gemini smoke test | PASS | 8/8 HTTP 200, 8/8 valid JSON, 8/8 `lifter_visible`, `$0.04055` total spend (cap `$0.05`) |

## 5. Not run

- **`:app:connectedDebugAndroidTest`** — not run (launches `MainActivity` against live DB/DataStore on the owner's personal Pixel 9). Manual emulator command:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```
- **On-device live voice / CameraX snapshot test & `DEV-10` self-test** — not run yet (APK not yet installed on Pixel 9). Manual verification after install: open Settings → `DEV-10` Device Self-Test; open Bench Press camera with voice commands on; lie flat with head hidden behind chest and say `"Coach, check camera"` — confirm `"Checking camera..."` followed by the Helium verdict (and confirm saying `"Coach, start"` while it checks suppresses the reply); repeat in airplane mode to confirm the offline bench message; check Settings → AI Usage & Cost History for the `"Pre-set • gemini-helium (camera_check)"` row.

## 6. Known gaps & Section 19 items encountered

- **Trigger scope:** Fallback runs on `NO_LIFTER` only (`PARTS_HIDDEN` stays instant/offline with `M_TRK1`'s wording).
- **Single-frame still nuances observed in live smoke test:** On `s176_2s`, both models correctly flagged `TOO_STRAIGHT_ON` and `HEAD_HIDDEN`, but set `plate_visible = true` because the far/angled plate face remained partially visible in perspective even though automated plate tracking failed on `set 176`. On `s173_175_2s`, `gemini-helium` correctly advised raising the camera higher for `HEAD_HIDDEN`, while also suggesting moving slightly toward the feet (closer/higher is the stronger fix).
- **Per-call token count:** Actual cost averaged `~$0.005`/call (`1,547` prompt tokens including schema + prompt + `MEDIUM` image, plus `96–700` output/thought tokens) rather than `~$0.002–$0.003` initially estimated.
- **Unrelated issue left for a separate milestone:** The `set 175` duplicate-set orphan-recovery race (`startBackgroundLiveSetAnalysis` vs. `recoverOrphanedLiveSetVideosLocked`) is intentionally untouched here and queued as a separate follow-up (`M_DEL2`).
