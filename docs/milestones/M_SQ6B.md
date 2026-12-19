# M_SQ6B — Recover a squat descent that started before detection

Approved 2026-12-19 at 01:10 Pacific. Base `9e68af5`. No schema, network, plate tracking, or coaching-rule changes. This is a count fix, not a new judgment of knee lockout.

## What changed

- **SEG-2:** On the Dec 18, 10:55 PM rear squat, the first rep set the travel reference at 68.317 cm. Rep 5 reached the top and passed flexion, but shoulder travel was measured starting at 24.656 s, after descent had already started. Its 39.770 cm missed the unchanged 60% threshold of 40.990 cm. Four preceding samples were already available at 24.456–24.556 s. The oldest alone suggested 47.67 cm; using the median of the earliest three supported samples gives **46.964 cm** against the original filtered bottom. These are estimates from shoulder positions, not a direct measurement of squat depth.
- **SEG-2, SEG-7, CUE-7:** `LiftStateMachine.computeCleanSquatBarRomCm` rechecks only a squat short on travel with a reference available and successful flexion and ascent checks. `bufferedSquatTopCm` walks back over a continuous descent, stopping at an invalid timestamp, gap, reversal or jump. It cannot reach into the previous rep, rely on a lone high point or change the hip fallback, a failed ascent, an end-of-stream decision or an already passing measurement. If the extended travel still falls short, keep the original result. Raw timestamps and the concentric speed calculation are unchanged. No knee-angle threshold is relaxed, and the SQ-6 cue remains disabled by default.
- **Section 0 #3:** Threshold Editor → Segmentation: `segSquatRomLookbackMs` 250 (0 disables), `segSquatRomMinLeadFrames` 3 (median requires three; only frames already in the short setup buffer are eligible), `segSquatRomMaxGapMs` 120, `segSquatRomMaxSpeedCmPerS` 120. These are preliminary limits, not population-validated constants.
- **SEG-6:** The live counter and post-set segmenter share this rule. The live utterance list gains only the missing count on the target set. No camera checks, form rules or cue gates changed.
- **DEV-12:** `SquatBufferedTravelTest` covers the settings and bounds, delayed recognition with a lower finish through the real live and offline pipelines, unchanged phase times and velocity, spurious jumps and gaps, a genuinely short movement, an interrupted descent and a failed ascent. Existing v6 evaluation and baseline are unchanged. No saved media or landmarks are committed.

## Local replay

Replayed all 49 available Back Squat landmark streams in the previous and updated core, then with lookback disabled. Same raw input and metadata per run; saved scale for offline, live auto-calibration, between-rep mode with counting on. Compared measured and failed reps, travel, phase timestamps, speed, count-only result, trim bounds and live utterances. These are same-data regressions, not an independent accuracy estimate.

| Dec 18 recording | Before | After |
|---|---|---|
| 10:55 PM, rear (144) | 4 counted, 1 failed, both live and offline | **5 counted, 0 failed** both ways. Spoken sequence now reaches 5. Same trim 20–35,357 ms. Offline travel 39.77 → 46.96 cm (cutoff 40.99); live auto-scale 40.82 → 48.20 cm (cutoff 42.07). First four reps, fifth timestamps and speeds unchanged. |
| 11:02 PM, side (145) | Body: 3 live, 3 count-only after set. Plate: 5 saved. | Body unchanged. This change does not recover movements missing from pose; the phone already has five plate measurements. |
| Other 47 sets | Compared against previous core | No changes to the compared outputs. |

Disabling lookback reproduces the old results on 49/49. Using all available early frames unconditionally would increase travel by over 1 cm on 79 of the 182 retained movements, which is why this is a narrow recheck. Replay scripts and results: `scratch/m_sq6b/` outside git.

## Verification

Targeted mutation check: **14/14 caught by JUnit assertions**, original bytes restored. Compile failures were not counted as catches. All eight planned local gates ran with `--rerun-tasks --no-daemon` (3m 52s). No JUnit failures, errors or skips. The opt-in live smoke test returns without sending a request when not configured; see below.

| Local gate | Result |
|---|---|
| `:core:test` | 428/428 across 56 classes |
| `:core:jacocoTestReport` and `:core:jacocoTestCoverageVerification` | Line 95.01% (15,869/16,702); instructions 91.51% (113,029/123,511); branches 74.35% (9,091/12,227) |
| `:core:evalSavedSets` | No regressions; 65/71 shown counts correct (v6). Dec 18 is scored separately in the 49-set check above. |
| `:app:testDebugUnitTest` | 246/246 across 32 classes including integration, robustness, request and Compose tests |
| `:app:assembleDebug` | 263,177,165 bytes (251.0 MiB), SHA-256 `809653084160d0880b7a7757435f2900921edfa2a1eb7e3aaf7ec7a46a1cb163` |
| `:app:verify16KbAlignment` | Pass, 7 arm64 libraries |
| `:app:checkNoAgplDependencies` | Pass |
| `:app:checkNoRealMediaInRepo` | Pass |

## Pixel 9 installation — Dec 19, 2026, 12:10:56 PM Pacific

Owner-approved install of `5192b02`, `versionCode=13`. With no active camera, stopped the app, backed up the database including its WAL, Settings, repair preferences and file listings, and verified integrity, zero pending uploads/unclaimed recordings, and the five repaired Dec 18 11:02 PM rep rows before installing with `adb install --no-streaming -r`. The installed base APK SHA-256 matched the artifact above. Cold start returned `Status: ok` in 1,136 ms. The process stayed alive through verification, with no crash or database error markers in the checked 6,788 log lines.

After stopping the app, all 16 SQLite tables including sequences matched the pre-install snapshot (136 sets and 284 reviews); foreign-key and integrity checks passed. Settings (53,778 bytes), repair markers, and the names and sizes of 638 regular workout files were unchanged. No paid re-review or history rewrite. Dec 18 10:55 PM (144) still holds four counted body reps in History; the new fifth count was verified by replay, not by overwriting the recording. Dec 18 11:02 PM (145) retains all five plate reps, identical to the original backup. App left stopped and safe to open. Local backups: `scratch/m_sq6b/phone_before_install` and `phone_after_install`, outside git.

## Not run and manual preflight

- No live Gemini smoke or paid review. With a separate budget and the test key supplied via `FORMCOACH_GEMINI_API_KEY`, run `./gradlew :app:testDebugUnitTest --tests '*GeminiContractIntegrationTest.*Opt-in Live Gemini smoke test*' --rerun-tasks` and check `app/build/reports/live_gemini_smoke_report.json`. No new live token, cost or model latency measurements. Study and tests used $0 of paid calls.
- Emulator UI: local emulator previously reported unauthorized. Authorize a test emulator, disconnect personal devices, verify only the emulator is listed as `device`, and run `./gradlew :app:connectedDebugAndroidTest`.
- Physical workout and hardware acceptance not run. Run Settings → Self-Test → Run Full 8-Point Self-Test (its key check makes an API request). Record the binding path and sustained pose fps over 60 s (target ≥25), verify the audio count against a complete squat set, compare History with the video, and check the cue log and recording timestamps. No hardware fps, thermal or audio latency result is inferred from replay.

## Limits and Section 19

One owner-confirmed target recording. Additional independent workouts are needed to estimate false-count risk. A missing or ambiguous shoulder track, too few preceding observations, or a gap can still leave a rep uncounted. The app does not rewrite existing History on upgrade. This does not decide whether a lower finish is caused by knee bend, trunk posture or camera perspective.
