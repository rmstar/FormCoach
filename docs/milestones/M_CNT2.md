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

## Pixel 9 installation, repairs, and re-reviews — Dec 22, 2026

Owner authorized installing the combined build (`5687203`, carrying `M_AUDIO1` `94bb946`, `M_RDL3` `c7cfade`, `M_OHP1` `ce6c97c`, `M_PSZ1` `bdcb8b7`, and `M_CNT2` `5687203`), running the 4 offline Dec 22 History repairs, and re-running Gemini on the 5 failed Dec 22 reviews.

- **Pre-install backup & install (`22:44:50` PST):** With the Pixel 9 unlocked (`RUNNING_UNLOCKED`) and no active camera, stopped the app and backed up the DB (including WAL), Settings DataStore (`57,424` bytes, SHA-256 `26c3700ae512…`), repair prefs, and `696` file entries to `scratch/dec22_install/phone_before_install` (0 diffs vs `scratch/dec22/work.db` across all 16 tables; `149` sets, `744` reps, `297` reports, `1,319` faults, `823` cue logs, `455` snippets, `user_version=13`, `integrity=ok`, `fk=[]`, `0` queued sets, `0` unclaimed `live_set_*.mp4` files; encrypted key prefs were not retained). Installed with `adb install --no-streaming -r` (`versionCode=13`); installed base APK SHA-256 matched `8f47031595cbc4d5c9bc1ecee949c37dba6c7373224bd3ab24a29ed4dbbbb25c`. Cold start returned `Status: ok` in `1,525 ms` with zero app crashes or SQLite errors across `10,151` checked log lines (only routine ONNX Runtime telemetry finalizer and `VibratorInfo` HAL noise).
- **Routine first-launch landmark repair (`phone_after_install`):** Because this was the first cold start after the Dec 22 workout, `reconcileAndRepairRealWorkoutHistory` stamped `repair_logic_version_set_{146,148,153,156}=25` offline (`$0`, Settings DataStore byte-identical at `57,424` bytes):
  - **Set 153 (5:15 PM press):** auto-repaired by `M_OHP1` from **6 → 5** counted reps; ROM `[64.0, 63.3, 67.0, 76.9, 91.8, 63.3] → [64.0, 63.3, 67.0, 71.0, 69.3] cm`, mean velocity `[0.22, 1.38, 1.25, 0.86, 4.02, 6.96] → [0.22, 1.38, 1.25, 1.13, 1.38] m/s`; refreshed `rules_only` report `308` (`+3` snippets, retry notice preserved); landmarks JSON `6,280,508 → 6,279,272` bytes.
  - **Sets 146 & 148:** `+16–17 ms` `trimmed_end`/`video_duration` adjustment only; `0` rep/fault changes (`148` retained `PLATE_COUNT_DIFFERS`).
  - **Set 156:** `scale_px_per_cm` `3.625 → 3.635` (`0.1 cm` ROM rounding) and `trimmed_end` `+20 ms`; `5/5` reps and `STRAIGHT_LEG` unchanged.
- **Offline UI repairs (`phone_after_4_repairs`, `$0`, Settings byte-identical, `0` file changes):**
  - **Set 158 (5:23 PM RDL):** *Change variation → Straight-Leg Deadlift / RDL* (`variant_user_selected: 0 → 1`, `trimmed_end` `+22 ms`, report `309`); all 5 `PLATE_TRACKED` reps unchanged (`0.57 m/s` avg).
  - **Set 157 (5:22 PM RDL):** *Change variation → Straight-Leg Deadlift / RDL* (`variant_user_selected: 0 → 1`, `trimmed_end` `+22 ms`, report `310`), then *Re-measure from Barbell Plate*: D-FINE hit in `2,836 ms` over 2 frames (`[0.612, 0.478, 0.774, 0.561]`), `M_PSZ1` matched `"on-device Kensui 5 lb (visual)"` at `20.5 cm` (`HIGH`), `scale=1.95 (small_plate_verified)`, `5 reps`, `lock=1.0`; ROM `[83.8, 87.8, 87.8, 84.6, 93.3] → [38.2, 40.0, 40.0, 38.5, 42.4] cm` (median `87.8 → 40.0 cm`), mean velocity `[1.29, 1.54, 1.55, 1.51, 0.52] → [0.59, 0.70, 0.70, 0.69, 0.24] m/s` (avg `1.28 → 0.58 m/s`, median `1.51 → 0.69 m/s`); wrong-plate warning cleared.
  - **Set 154 (5:16 PM press):** *Re-measure from Barbell Plate*: D-FINE hit in `4,379 ms` over 3 frames (`[0.357, 0.402, 0.558, 0.493]`), `M_PSZ1` matched `"on-device Kensui 5 lb (visual)"` at `20.5 cm` (`HIGH`), `scale=2.15 (small_plate_verified)`, `5 reps`, `lock=1.0`; ROM `[115.2, 113.8, 115.5, 114.4, 109.1] → [52.5, 51.9, 52.6, 52.1, 49.7] cm` (median `114.4 → 52.1 cm`), mean velocity `[2.07, 1.96, 1.97, 1.81, 1.58] → [0.94, 0.89, 0.90, 0.82, 0.72] m/s` (avg `1.88 → 0.85 m/s`, median `1.96 → 0.89 m/s`); wrong-plate warning cleared.
- **Gemini re-reviews via UI *Retry* (`gemini-4-carbon`, `deep`, `0` thinking, `0` cached; 4 transient HTTP 503 rows `311, 314, 315, 316` at `$0.00` each):**

| Set | Report | Tokens (in / out) | Cost | Latency | Observed / Variant | Compared With |
|---|---|---:|---:|---:|---|---|
| 147 (5:04 PM squat) | `r312` | 51,202 / 1,111 | `$0.227028` | 190.8 s | 5 / `HIGH_BAR` | `146` |
| 152 (5:12 PM squat) | `r313` | 55,010 / 1,067 | `$0.241380` | 55.1 s | 5 / `HIGH_BAR` | `151` |
| 153 (5:15 PM press) | `r319` | 48,450 / 1,292 | `$0.219640` | 28.5 s | 5 / `STRICT_PRESS` | — |
| 157 (5:22 PM RDL) | `r317` | 34,457 / 523 | `$0.148288` | 122.9 s | 5 / `STRAIGHT_LEG` | `156` |
| 158 (5:23 PM RDL) | `r318` | 34,311 / 520 | `$0.147644` | 182.3 s | 5 / `STRAIGHT_LEG` | `157` |

  Subtotal: **`$0.983980`** (`223,430` in, `4,513` out). Combined Dec 22 spend including the 5 valid synthetic smoke tests (`$0.427240`): **`$1.411220`** measured (**`$2.411220 / $10.00`** including the `$1.00` reserve for the timed-out `M_RDL3` smoke attempt). On `set 157`, re-analysis preserved `"on-device Kensui 5 lb (visual)"` (`20.5 cm`, `scale=1.95 (small_plate_verified)`). On `set 153`, the empty-bar trampoline box was rejected (`rep_count_mismatch(1/5)`), preserving `5` `MEASURED` reps.
- **Post-repair verification (`phone_after_all`):** `integrity=ok`, `fk=[]`, `149` sets, `743` reps, `309` reports, `1,316` faults, `823` cue logs, `472` snippets (`+17`, `0` removed), `713` regular files (`+17` snippet MP4s, `0` removed, `2` resized: Settings DataStore `57,424 → 59,055` bytes, `set 153` landmarks JSON `6,280,508 → 6,279,272` bytes). All sets `1..145` (plus their reps, faults, and reports) and all `823` `cue_logs` are byte/row-identical to `phone_before_install`. All `13/13` Dec 22 sets (`146..158`) are `analyzed` (`deep`) with `5/5` counted reps. Zero app crashes during the repair/re-review session (PID `29509`). Removed `/sdcard/fc_ui.xml` and left the app force-stopped.

## Pixel 9 DEV-10 self-test & emulator E2E — Dec 22–23, 2026

- **Pixel 9 DEV-10 self-test (`2026-12-22 23:58:23` PST, `5687203`, `scratch/dec22_install/self_test_latest.json`):** Ran *Developer & Demo Tools → Self-Test → Run Full 8-Point Self-Test* with the phone unlocked (`Google Pixel 9`, SDK 37, `thermalStatus = NONE`). All **9/9** items passed (`CAM_BITRATE`: 2 cameras, target `2.50 Mbps`, `EncoderProfiles` default `12.0 Mbps`; `TRIPLE_BINDING`: configured, `micFeature=true`; `POSE_LOAD_INFER`: `Initialized=true`, `Delegate=GPU`, single-frame `630 ms` incl. model load; `SUSTAINED_POSE_FPS`: `1243` frames / `41.4 s` in `176 ms`, `7061.3 fps`, `235.4×` real-time; `MICROPHONE`: hardware/recognizer/permission `true`; `TTS_AND_CUES`: TTS available, WAV cache `100/100`, `39` cues within word limits; `FREE_STORAGE`: `63.33 GB`; `NETWORK`: online; `API_KEY`: verified against `gemini-3.8-flash`, `< $0.0001`). *Caveats:* `TRIPLE_BINDING` checks a static configuration string without opening CameraX live, and `SUSTAINED_POSE_FPS` benchmarks offline `SetLocalizer` + `RulesEngine` on pre-generated synthetic deadlift frames rather than live CameraX + MediaPipe. Post-run snapshot diff vs `phone_after_all`: `0` diffs across all 16 SQLite tables (`integrity=ok`, `fk=[]`), Settings DataStore and repair prefs byte-identical, files `713 → 714` (`+ files/self_test_latest.json` `2,433` bytes only), zero crashes; app force-stopped.
- **Emulator E2E (`2026-12-23 00:10:22` PST, `Medium_Phone_API_37.0(AVD) - 17`, `ANDROID_SERIAL=emulator-5554`):** Terminated the stuck unauthorized `emulator-5554` process, cold-booted (`-no-snapshot-load -no-snapshot-save -no-boot-anim -qt-hide-window`), and confirmed `device` authorization. Updated `FormCoachEmulatorEndToEndTest.kt` (test-only, no production changes, no weakened assertions): widened cold-start `waitUntil` waits for `txt_exported_diagnostics` (`10 s → 30 s`) and `self_test_summary` (`15 s → 30 s`) for first-time MediaPipe GPU delegate shader compilation on the 1-vCPU emulator; temporarily toggled `sq1PhoneDepthEnabled = 1.0` for Step 7 (restored at cleanup) matching `FormCoachUiFlowRobolectricTest` after `M_DEPTH2`; asserted `trends_variant_overview` and tapped `chip_history_lift_back_squat` before checking `trends_kpi_strip`. Ran `./gradlew :app:connectedDebugAndroidTest` strictly targeting `emulator-5554` (Pixel 9 `lastUpdateTime` remained `2026-12-22 22:44:50`, untouched): **2/2 passed** (`ExampleInstrumentedTest.useAppContext` `0.001 s`, `FormCoachEmulatorEndToEndTest.scriptedEndToEndJourneyOnFileFrameSourceAndRecreation` `42.772 s`, incl. `FormCoachSelfTest` 9/9 passed on `GPU` delegate `846 ms`, `15242.3 fps`, `18.77 GB` free, `JVM Heap used=29.6 MB / max=576.0 MB`). Emulator shut down cleanly after completion.

## Not run / Section 19

Section 19: requires a stationary phone and a visible lateral component. Straight toward-camera motion, brief departures and hidden feet can still get through. No attempt to infer bar release from an occluded wrist.

- Physical live workout, live CameraX + MediaPipe pose speed over 60 s (target ≥ 25 fps), 30-min continuous heat/battery check, and real spoken-cue delay not yet measured on the installed build (`M_OHP1` and `M_PSZ1` were exercised on stored Dec 22 recordings and DEV-10 9/9 ran on the Pixel 9 above). On a live workout, verify `M_AUDIO1` (back-to-back sets with no summary interruption; owner will test next session), `M_RDL3` (unpinned RDL label with uploads off), and `M_CNT2` (five squats from behind, re-rack, walk diagonally out of shot; plus a slow fifth rep after a long pause).
