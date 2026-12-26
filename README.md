# FormCoach — Barbell Technique & VBT Coach

FormCoach is an Android barbell lifting coach (**Deadlift**, **Back Squat**, **Bench Press**, **Overhead Press**) combining **on-device deterministic 2D/3D pose biomechanics**, **Velocity-Based Training (VBT) longitudinal analytics**, and **post-set multimodal video + exact-frame keyframe + kinematic JSON debriefs** powered by Gemini (`gemini-4-carbon` and `gemini-3.8-flash`).

> **Coaching Disclaimer (`SAFE-1..3`):** FormCoach is a training aid, not medical advice or a substitute for a qualified strength coach. Automated feedback can be wrong, lift within your ability, and remember **the app cannot spot you**. Stop immediately if you experience sharp pain or dizziness.

---

## Quick Start (`OSS-1`: Zero-Secret Clone, Build & Verify)

FormCoach builds, runs, and passes its full unit, coverage, Robolectric UI, release optimization, and repository-hygiene gates **out of the box with zero secrets**:

```bash
./gradlew :core:test :core:jacocoTestReport :core:jacocoTestCoverageVerification
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
./gradlew :app:verify16KbAlignment :app:checkNoAgplDependencies :app:checkNoRealMediaInRepo
```

- **Without a Gemini API key:** Runs 100% offline in **local rules-only coaching mode** (`GEM-8`, `NFR-7`) with full live voice cues, VBT analytics, Coach Telestrator freeze-frames, and landmark replay (`DEV-2`, `DEV-9`).
- **With a Gemini API key (`SEC-1`):** Enter your Gemini API key in **Settings → Gemini API Key** (or `local.properties` `GEMINI_API_KEY` for local sideload convenience). Keys are stored exclusively in `EncryptedSharedPreferences`, sent only via `x-goog-api-key` headers (never in URLs), never logged, and explicitly redacted from `DEV-7` corpus bundles and `DEV-11` diagnostics exports.

---

## Production Deployment Path (`SEC-1`)

This personal prototype uses user-entered developer API keys stored in Android Keystore-backed `EncryptedSharedPreferences`. Before any multi-user or Play Store distribution:

1. **Migrate Client Authentication to Firebase AI Logic + Firebase App Check (Play Integrity):**
   - Replace raw `x-goog-api-key` client calls in `RealGeminiClient` with the **Firebase AI Logic SDK** (`com.google.firebase:firebase-ai`) backed by **Firebase App Check (`PlayIntegrityProviderFactory`)** so raw Gemini Developer API keys never ship in APKs or touch end-user devices.
2. **Per-User Quota & Backend Token Brokering (Optional):**
   - Enforce per-UID daily token budgets via Cloud Functions / Cloud Run proxy if billing is centralized rather than BYO-key.
3. **Network & Privacy Invariants (`SEC-2`, `PRIV-1..4`):**
   - Maintain zero third-party analytics/telemetry SDKs, strip audio tracks on upload (`VideoProcessor`), honor `UploadPolicy` (`WIFI_ONLY` default), and retain `StorageRetentionManager` (`14`-day raw video auto-deletion while preserving snippets, metrics, and pinned Personal Baselines).

---

## Architecture Overview

- **Interactive System Design & ADRs:** Open [docs/system-design/index.html](docs/system-design/index.html) in any browser for the full interactive architecture document (all 18 ADRs, rejected alternatives, latency/bitrate/token calculators, animated pipelines, and 21 external primary-source citations), or browse individual ADRs in [docs/adr/README.md](docs/adr/README.md).
- **`:core` (Pure Kotlin, `TEST-4`, ≥ 90% JaCoCo line coverage enforced — currently `95.1%`):**
  - **Pose & Framing (`POSE-1..13`, `FRM-1..9`):** `OneEuroFilter` smoothing, visibility-hold gating, near-side selection, standing & lying-bench `px/cm` scale calibration (`Geometry.benchScalePxPerCm`), index-finger occlusion gating (`BP-6`), and lift-specific `FramingEvaluator`.
  - **State & Variant Auto-Detection (`SEG-1..7`):** `LiftStateMachine`, `SetLocalizer` (`0 s / 15 s / 90 s` lead-in invariance `REC-7`), `SquatVariantClassifier` (`High Bar`, `Low Bar`, `SSB`, `Box Barbell`, `Box SSB`), `BenchVariantClassifier` (`Flat`, `Paused`, `Close-Grip`, `Incline`), and `OverheadPressVariantClassifier` (`Strict`, `Push Press`).
  - **Rules, Cues, Overlays, VBT & Voice (`Section 7–11`):** `RulesEngine` (`DL-1..13`, `SQ-1..12`, `BP-1..10`, `OP-1..8`), `BaselineCalculator` (`BASE-1..3`), `CueArbiter` (`CUE-1..12`), `CorrectedPoseGhostCalculator` (`OVL-8`), `ReferenceRepGhostCalculator` (`OVL-4`), `LongitudinalTrendsCalculator` (Best/First/Last rep speed, Velocity Loss %, MVT reserve, Grind Ratio, Squat Depth & Stacked Fault trends), `PostRepEnrichmentCoordinator` (`GEM-12..14`), and `VoiceCommandParser`.
- **`:app` (Jetpack Compose, CameraX, Media3, MediaPipe Tasks Vision GPU, Room v2, OkHttp SSE):**
  - `CameraXFrameSource` (`720p30 @ 2.5 Mbps` `CAM-3`, `CAM-6` 2-stream fallback, `CAM-8` thermal degradation ladder) & `FileFrameSource` (`TEST-1`).
  - `OfflinePosePass` (`POSE-12`), `VideoProcessor` (sync-frame trim without re-encode `REC-3`, `OPTION_CLOSEST` exact phase stills `GEM-3`), `RealGeminiClient` (`GEM-1..19` including `GEM-17` streaming summary TTS & `GEM-19` implicit context caching), `VoiceCommandController`, `StorageRetentionManager`, and `TrendsComponents` (3-layer KPI + interactive charts + comparative set/rep tables).

---

## Known Limitations, Risks & Mitigations (`Section 17` & `CUE-9`)

| # | Limitation / Risk | Mitigation in FormCoach |
|---|---|---|
| 1 | Single side-view camera cannot measure frontal-plane faults (knee cave, bar tilt, lateral hip shift) | Side view treats `DL-12`, `SQ-8/9`, `BP-8/9`, `OP-8` as Gemini visual-only assessments (`Section 0 #4`); dedicated front/foot-end camera mode measures `SQ-8`, `SQ-11`, `BP-8`, and `OP-8` deterministically |
| 2 | Surface pose landmarks have no intervertebral spine points (`DL-12` lumbar flexion) | Assessed visually via Gemini on exact-frame phase stills with confidence badges; never claimed as a live geometric rule |
| 3 | Limb proportions alter "ideal" back/shin angles across lifters | Constraint-based checks + per-`(lift, variant)` **Personal Baselines** (`BASE-1..3`) + lifter's own **Best Rep Ghost** (`OVL-4`) & bone-length-preserving `OVL-8` setup ghosts |
| 4 | 45 cm plates, rack uprights & gym bystanders occlude joints | Strict landmark visibility gating (`>= 0.6–0.65`), midfoot/shoulder plumb fallbacks, `not_evaluated` bookkeeping, multi-person warning (`FRM-3`), and silence over guessing (`CUE-7`) |
| 5 | Monocular world-landmark `z` depth is noisy | Squat depth (`SQ-1`), bar drift, and touch points use calibrated image-plane coordinates; no 3D claims in v1 |
| 6 | Heavy barbell lifts punish noisy real-time CV chatter | Tripod + `FramingChecklistCard` + `≥ 15 fps` confidence gate + concise `≤ 6w` / `≤ 12w` external cues; zero speech during concentric (`CUE-1`) |
| 7 | Vision models can hallucinate or over-coach | Authoritative kinematic JSON ground truth, `≤ 3` ranked issues with clip timestamps, strict OpenAPI `responseSchema` + repair retry, `disagreement_with_measurements` note, and per-issue 👍/👎 feedback |
| 8 | Gemini video API defaults to `1 fps` if unspecified | Explicit `videoMetadata.fps` (`8 fps` `≤60 s`, `5 fps` `60–90 s`) on every REST request + `OPTION_CLOSEST` 768 px phase stills (`GEM-3`) |
| 9 | Cloud debrief token cost across multi-set workouts | `GEM-19` `≥ 6,144`-token static prefix implicit caching, `CostEstimator` + `UsageScreen` ledger, and 1-tap `gemini-3.8-flash` Quick Summary |
| 10 | Emulator lacks real gym camera optics; no Firebase in prototype | `TEST-1` `FileFrameSource` for deterministic CI + physical Pixel 9 hardware verification + documented Firebase AI Logic + App Check path above |
| 11 | CameraX triple stream & long-session thermal throttling | `CAM-6` automatic 2-stream fallback + `CAM-8` `PowerManager` thermal ladder (`SEVERE` → Lite model; `CRITICAL` → pause video encode, keep live cues) |
| 12 | **Bluetooth audio latency (`~150–250 ms`, `CUE-9`)** | Pre-synthesized `SoundPool` `.wav` cache (`< 20 ms` dispatch) + transient audio ducking; **Mode A** works great on Bluetooth earbuds, while **Mode B** (eccentric cues) is recommended with the phone speaker |
| 13 | Coaching safety & liability (`SAFE-1..3`) | Mandatory first-launch disclaimer, prominent `safety_flag` banner, and strict `CUE-11` ban on `"push through"` or spotter `"stop"` commands |
| 14 | Threshold tuning across real gym setups | In-app `DEV-1..11` suite (`LandmarkRecorder`, `LandmarkReplayer`, live `ThresholdEditor`, `GroundTruthLabelScreen`, and `CorpusBundleExporter`) |

---

## Saved-Set Regression Eval (`DEV-12`)

Real recorded sets are replayed through the on-device pipeline and scored against rep counts confirmed by the lifter, with a committed baseline as a regression gate. The recordings live in a private Google Cloud Storage bucket, not in git (`OSS-2`), and the bucket name is never committed (`OSS-1`): set it in the git-ignored `local.properties`:

```properties
formcoach.evalDatasetBucket=gs://<your-bucket>
```

Then `scripts/sync-eval-dataset.sh` and `./gradlew :core:evalSavedSets`. Details: [eval/README.md](eval/README.md). The task is optional; the repository builds and tests without the dataset.

## Repository Hygiene (`OSS-2`)

No real workout videos, photos, or audio are tracked in git (enforced by `:app:checkNoRealMediaInRepo`). Install the local pre-commit hook with:

```bash
cp scripts/pre-commit-media-check.sh .git/hooks/pre-commit
chmod +x .git/hooks/pre-commit
```
