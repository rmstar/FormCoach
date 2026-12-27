# FormCoach — Future Enhancements & Backlog

## Completed
- [x] **Adaptive Cue Muting / Deprioritization from Thumbs-Down (`👎`) Feedback** *(implemented in `M_FB1`, 2026-12-23, `CUE-12`)*:
  - Per-issue (`btn_issue_down_<n>`) and per-report (`btn_feedback_down`) thumbs-down ratings are stored locally in Room (`feedback` table), mute repeated downvoted live cues automatically, and inject a deprioritization note into `GeminiDynamicPromptBuilder`.
- [x] **Benchmark `gemini-helium` and `gemini-4-hydrogen` (LOW & MEDIUM thinking)** *(completed 2026-12-24, `$2.31` total spend across 56 runs on the 14 ground-truth sets)*:
  - **`gemini-helium` (`LOW` & `MEDIUM`):** **14/14 (100%)** exact rep count (including **6/6** hard occluded/phone-wrong sets where Carbon `LOW` scored 2/6), **14/14** exact lift, **0** busy/503 errors across all 28 calls, median **19.1–21.4 s** total latency, at **`$0.0769` (`LOW`) / `$0.0918` (`MEDIUM`)** per set (**51–59% cheaper** than `gemini-4-carbon`'s `$0.1863` on the same 40.8k-token prompt). All raw JSON responses saved for zero-cost fault precision/recall scoring once Stage 1 human labels are completed.
  - **`gemini-4-hydrogen` (`LOW` & `MEDIUM`):** **0/28** succeeded (**84/84 HTTP 503 UNAVAILABLE** under current demand spikes); unsuitable as a primary debrief model right now.
- [x] **Simplify `GeminiPrices.kt` to Latest Active Pricing Only** *(implemented in `M_PRICE2`, 2026-12-24, `GEM-8`)*:
  - Removed historical pre-Dec-2026/Jan-2027 date brackets and the completed one-time Dec-2026 backfill migration; added `gemini-helium` / `gemini-4-helium` (`$1.50/$7.50/$0.075`) alongside Carbon, Neon, Hydrogen, and Flash while keeping all historical Room/DataStore `actual_cost_usd` rows intact.
- [x] **Tighten Post-Set Trim Padding (`SetLocalizer.kt`)** *(implemented in `M_TRIM2`, 2026-12-24, `REC-2` / `REC-3`)*:
  - Replaced greedy first-to-last start-posture trimming with start-posture island grouping (`segTrimIslandGapSec = 0.8 s`, `segTrimMinIslandSec = 0.8 s` in Settings): unbroken pre-rep setup holds and post-rerack standing stretches are anchored tightly to `[firstRepStartMs - leadIn, lastRepEndMs + leadOut]`, bringing **all 6/6 measured clips > 60 s** under `60 s` (`8 fps`) and cutting **`16.2%`** of trimmed duration across measured sets while preserving every separate missed-rep island (`set 50`, `set 143`, `set 117`).
- [x] **Stage 1: Complete Blind Per-Rep Fault Labels on the 14 Benchmark Sets (`labels_part1_test_sets.csv`)** *(completed 2026-12-25)*:
  - Scored all saved reviews across Carbon, Neon, Flash, and Helium at `$0` extra API spend: `gemini-helium (LOW)` ranked #1 on every metric (`40.0%` fault F1 vs Carbon's `36.0%`, `14/14` reps, `0` busy errors, `59%` cheaper at `$0.077/set`), while exposing that **78–86%** of all cloud AI false positives were echoed from noisy phone `fault_flags` (`22.0%` phone precision).
- [x] **Promote `gemini-helium` to Default Debrief Model** *(implemented in `M_HELIUM1` / `ADR 16`, 2026-12-25)*:
  - Updated `ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID` to `"gemini-helium"` and added `debriefModelUserSelected` so existing installs with implicit `"gemini-4-carbon"` auto-upgrade cleanly while preserving explicit Settings overrides.
- [x] **AI Prompt-Independence A/B Experiment (Blind Video-Only vs. Advisory No-Flags vs. Baseline)** *(completed 2026-12-25 on `gemini-helium` `LOW` & `MEDIUM`, `$3.84` spend, `56/56` exact reps)*:
  - Pure blind video (`BLIND_VIDEO MEDIUM`) boosted precision from `31.2% → 75.0%` and kept `4/4` clean sets clean (while cutting ~6.8k input tokens & speeding up to `10–15 s`), but recall dropped `55.6% → 16.7%` because low-res video misses subtle wrist/angle faults (`BP-6` 0/4 blind vs 3/3 with phone rule).
- [x] **Part 2 Holdout Labelling (`labels_part2_nov28_sets.csv`, 8 sets) & Calibrated Hybrid Debrief Prompt (`M_HYBRID1` / `ADR 17`)** *(completed 2026-12-25; 22-set benchmark `$6.08` spend across 66 calls on `gemini-helium`)*:
  - Completed all 22 blind human-labelled sets (`14` Part 1 + `8` Part 2 clean holdout sets = `234` scorable cells, `18` positives, `12` clean sets). Part 2 revealed that phone `DL-10` dropped from `100% → 20.0%` precision (`4/5` clean deadlifts flagged falsely) and Carbon produced `3/3` visual `SQ-12` FPs on clean SSB box squats.
  - Implemented `M_HYBRID1` (`ADR 17`, Settings toggle `gemCalibratedHybridPromptEnabled = 1.0`): omits verbose `bar_path_cm` and raw `key_angles` from the Gemini wire JSON (while keeping full Room persistence untouched), filters phone flags to `100%`-precision allowlisted `candidate_flags` (`BP-6`, `SQ-3`, `DL-7`), switches `GROUND TRUTH RULE` to `VISUAL VERIFICATION RULE` (`0..3` issues, `issues: []` on clean sets), and adds an SSB / box-squat `SQ-12` visual guard.
  - Verified on all 22 labelled sets (`gemini-helium LOW`): false positives dropped **`93%` (`28 → 2`)**, precision nearly tripled (**`24.3% → 71.4%`**), combined F1 rose **`32.7% → 40.0%`**, clean sets kept clean jumped **`1/11 → 11/12`** (**`8/8`** with `0` scorable FPs on Part 2 holdout, `0/5` SSB `SQ-12` FPs), median latency dropped **`29%` (`18.4 s → 13.0 s`, TTFS `11.2 s`)**, and average cost fell **`12%` (`$0.0941 → $0.0830/set`)**.
- [x] **Gate `DL-7` to True Side Views (`M_DL7`, 2026-12-25):** Added `dl7MaxShoulderXDiffRatio = 0.18` (midpoint of `0.026–0.155` side vs. `0.213–0.309` oblique pull-phase spread), omitting `hip_vs_shoulder_rise_ratio` from `CalibratedHybridRepPayload` when oblique, and preferred active-rep frames for view-angle detection (`OfflinePosePass`).
- [x] **Dec 25 Squat Hardening (`M_TRIM3`, `M_TRK1`, `M_CUE3` / `ADR 19`, 2026-12-26):**
  - `M_TRIM3`: Fixed mid-descent single-frame hip-blip false `FAILED_REP` (`concentricEntryMinHipHeightCm` reset to `ECCENTRIC`), filtered deep squat-bottom frames from `FRONT_REAR` start-posture trim islands, and kept `segMissedRepTailSec` (`10 s`) on trailing incomplete reps. Bumped `eval/baseline.json` to **`66/71`** (`set 98` and `set 131` upgraded to `CORRECT_MEASURED`, `0` regressions) and verified `set 159` live on Pixel 9 (`3/3` plate-tracked reps, `0` faults).
  - `M_TRK1`: Lowered `TrackingCheck` visibility to `frmTrackingCheckMinVisibility = 0.5`, accepted heel landmarks alongside ankles for `FEET`, and updated pre-set `"Coach, check camera"` wording to distinguish live tracking lock from post-set review (`set 163` false knee-hidden windows `13 → 0`).
  - `M_CUE3` (`ADR 19`): Wired explicit left/right directional cues for `SQ-11`/`OP-8`/`BP-8` across pre-cached `SoundPool` audio, rep cards, focus, and video captions; disabled noisy on-device `SQ-11` by default (`sq11PhoneHipShiftEnabled = 0.0`, eliminating `75/104` = `72%` rear-view false alarms) and delegated visually to Gemini with explicit `LEFT`/`RIGHT` instruction; added neutral `"not measured on phone · no AI flag"` rep-card copy on side/oblique sets after a real AI review.

---

## Ready Next (High-Impact Follow-Ups)
- [ ] **Expand Human-Labelled Dataset Beyond 22 Sets (Part 3 from Dec Workouts) & Recalibrate/Improve Fault Recall**
  - With precision now at `71.4%` (`11/12` clean sets clean) under `M_HYBRID1` / `ADR 17`, recall sits at `27.8%` on subtle visual errors (`OP-4/6` front rack, mild `DL-10` lockout lean, `DL-12` rounding). **Part 3 (`69` unique sets, Nov 29–Dec 22) is loaded in the local Set Labeller (`0/69` done)** to evaluate/recalibrate individual on-device rules (including re-checking `M_DL7`'s `dl7MaxShoulderXDiffRatio = 0.18` oblique gate) and build toward Stage 3 (~300 sets).
- [ ] **Generalize Small-Plate Diameter Detection Beyond Calibrated Kensui Plates (`PlateFaceMatcher.kt`)**
  - **Owner decision (2026-12-24):**
    - [x] **Short term (`M_PSZ3`, `ADR 18`, 2026-12-25):** Implemented **box-guided online Gemini visual plate sizing** (`pltCloudVisualSizingEnabled = 1.0` under *Plate Tracking*): draws a dark-halo cyan rectangle outside D-FINE's moving-plate box on an exact `OPTION_CLOSEST` frame (`<= 1024 px`), queries `gemini-4-hydrogen` → `gemini-helium` (skipping `gemini-3.8-flash`) with a brand-free prompt at `MEDIA_RESOLUTION_HIGH`, `ThinkingLevel.LOW`, and `cacheControl.mode = OFF` (`~$0.005/set`), skips `earlyPlate`/manual/cloud-located/already `cloud-sized `/offline `PlateFaceMatcher` picks, reuses `earlyPlate` reps within `2%` with zero re-tracking, re-tracks once on non-45 cm discoveries, and falls back silently to D-FINE's offline anchor when offline or `LOW` confidence. **Verified live on Pixel 9 (`2026-12-25`):** `8/8` live workout sets (`159–166`) + `set 155` resolved on `gemini-4-hydrogen` (`HIGH`, `$0.0049–$0.0057/call`), `set 154` skipped with `0` cloud calls (offline `PlateFaceMatcher`), and `set 148`'s occluded D-FINE box triggered Hydrogen → Helium `LOW` rejection + `PLT-21` rep preservation.
    - [ ] **Long term (100% offline vision):** Once sample recordings with other plate brands/sizes exist, move to **offline 220 cm dual-plate barbell span** (for oblique/rear views where both collars are visible) and/or **on-device weight-number OCR** so any brand/diameter works with zero internet.

---

## Longer-Term ML Stages (ADR 15)
- [ ] **Stage 3: Fine-Tune a Fast Video Model (~300 Labelled Sets)**
  - Supervised fine-tuning on Vertex AI once ~300 labelled sets accumulate (~75/lift), pushing fault F1 well past zero-shot `gemini-helium`.
- [ ] **Stage 4: Train On-Device LiteRT Squat-Depth & Lockout Keyframe Classifier**
  - Permanently replaces ADR 13's disabled-rule stopgap (`SQ-1`, `SQ-4`, `SQ-6`). Requires ~30–50+ labelled squat sets spanning balanced good/parallel reps and genuine high-squat / soft-lockout examples.

---

## Future Platform & Hardware Milestones
- [ ] **Browser Companion Camera (2nd Synchronized Orthogonal Angle)** *(zero-install 2-camera rig — works on spare iPhone Safari, Android Chrome, iPad, or laptop)*
  - **Pairing & transport:** Primary Pixel 9 starts a local server on home Wi-Fi and displays a QR code; scanning it opens a standard web page (`getUserMedia` + `MediaRecorder` preferring `video/mp4;codecs=avc1` with `video/webm` fallback, Screen Wake Lock API + OLED dimmer overlay so Safari/Chrome stays awake).
  - **Secure context (HTTPS):** Support 100% offline self-signed LAN HTTPS (one-time cert trust) or static HTTPS + LAN peer-to-peer WebRTC so video never leaves the home network.
  - **Remote trigger & sub-frame sync (`< 2 ms`):** Pixel 9 sends WebSocket `START`/`STOP` automatically when a set starts/ends, emits a brief speaker sync chirp (or uses `"Recording."`) recorded by both mics, and aligns Camera B onto Camera A's canonical raw clock `t_rec` via audio cross-correlation before uploading the ~8–15 MB clip over 5 GHz LAN (`< 1 s`).
  - **Multi-view coaching & optional 3D path:** Attach Camera B (`2–4 fps` rear/front view for knee valgus, lateral hip shift, bar tilt, and symmetry) alongside Camera A (`8 fps` side view for depth, bar path, and plate speed) in Gemini debriefs (~`+$0.01–$0.02/set` on `gemini-helium`); optionally add fixed local **RTSP camera** support and one-time OpenCV stereo calibration for permanently wall-mounted home-gym rigs.
  - **ADR impact when built:** Will require a new ADR covering two-camera clock alignment, local HTTPS/WebRTC pairing, Room multi-clip schema, and multi-view Gemini prompt/cost trade-offs.

---

## Deferred Hardware Profiling & Public-Release Items
- [ ] **Profile Real Hardware Performance on Pixel 9**
  - [x] Measure on-device **D-FINE plate-detection pass latency** *(2026-12-25, Pixel 9, post-session-load `OnnxDfinePlateDetector` end-to-end per candidate: 3-frame `OPTION_CLOSEST` decode + CHW tensor fill + D-FINE-Small `672×672` FP32 ONNX `session.run()` + motion/face scoring)*: **`1,294–1,607 ms` per candidate frame** (`1,607 ms` / 1 frame on `set 155`, `4,444 ms` / 3 frames on `set 154`, `3,882 ms` / 3 frames on `set 148`; vs. `55–165 ms` raw ONNX `session.run()` on Mac CPU). Full-clip 2D `BarbellPlateTracker` (`trackPlate`) measured `22.1 s` (26 s press), `35.1 s` (29 s press), and `44.2 s` (33 s squat).
  - [ ] Profile isolated **plate-tracker peak RAM** with Android Memory Profiler (verifying the `< 35 MB` analytical bound) and isolated `session.run()` vs. `OPTION_CLOSEST` decode split.
  - [ ] Run a **60-minute continuous gym battery & thermal soak** (`adb shell dumpsys batterystats --reset` + `adb bugreport`, checking `≤ 40%` drain @ 50% brightness and `VIRTUAL-SKIN` / `soc_therm` curves).
- [ ] **Validate Plate-Tracked Bar Speed Against a Physical Linear Velocity Transducer**
  - Benchmark absolute `m/s` accuracy (and quantify the `~5–6%` detector box padding bias) against a rotary encoder such as GymAware or Vitruve.
- [ ] **Public Play Store Auth & Billing Migration (ADR 4)**
  - Swap `RealGeminiClient` behind `GeminiClient` to **Firebase AI Logic + App Check (Play Integrity)** backed by Google Play Billing subscriptions or per-user monthly review quotas.
