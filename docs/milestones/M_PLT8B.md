# M_PLT8B — Keep plate measurements after a failed review

Approved Dec 19, 2026, 00:29 Pacific, including correction of the Dec 18 11:02 PM side squat. Parent `ff9189e`; schema and `versionCode` remain 13. No new thresholds, migrations, model calls or changes to counting rules.

## Cause and changes

- **PLT-7, PLT-21:** A failed review never ran the plate search, but passed `plateTracked=false` into the outcome calculation. That changed a plate set to a body-measured set without changing any rep rows. On startup the landmark repair no longer recognized the plate measurements. `OfflinePosePass.reanalyzeExistingSetUnguarded` now records a new analysis outcome only after successful AI review. A failed attempt leaves the prior source, count, AI metadata, disagreement, anchor, measured rows and cue marks intact. A saved box alone is not proof that its measurements were accepted. When a successful review cannot find the plate again but retains the existing plate rows, their label follows the rows. The existing vote still applies to new results.
- **GEM-4:** On failure use the saved, counted plate rows for the local summary callback, report and JSON, not the body-only estimate or number of decodable timestamps. The failure notice remains available for manual retry. A landmark-only recheck retaining plate rows uses their count too. Existing saved reports are not rewritten.
- **GEM-1, PRIV-1, PLT-7:** Removed the unconditional startup review of the two newest local-only sets. Both history-repair passes leave `queued` rows to the existing network and upload-policy gate. A rules-only report, even a recent failure with a configured key, is not a queue entry. Explicit retries, recovery of a genuinely unsaved recording, and in-request retries are unchanged.

## Regression tests and replay

The original build reproduced the source change (`PLATE_TRACKED` → `MEASURED`), two unrequested reviews, and a lost queued upload. `RemeasureFromPlateRobolectricTest` exercises real segmentation, plate tracking, fault preservation, a transport timeout via an intercepted `RealGeminiClient`, schema and HTTP failures, an unchanged plate track after a search miss, and a saved pick rejected by PLT-21. `StartupSettingsRaceRobolectricTest` exercises history repair with an available key, local and failed reports, a manual retry, and a queued live recording on metered then unmetered networks.

On a Mac copy of the Pixel database, the proposed one-row repair passed SQLite integrity and foreign-key checks, changed only the measurement source on set 145 and affected zero rows when repeated. With that database in Room, the real saved landmarks, a local video copy and a simulated schema failure, three runs of startup history repair produced zero automatic reviews and zero plate-locator calls. The requested review had 0 body measurements, 3 count-only reps, 20 still instants and explicit 8 fps. Both stored and spoken callback summaries reported 5. The 5 original rep rows matched exactly. The test used no live API and no media was added to git.

## Checks

Targeted mutation check: **15/15 caught by JUnit assertions**, original bytes restored. Compile failures were not counted as catches. All eight planned local gates ran with `--rerun-tasks --no-daemon` (3m 37s). No JUnit failures, errors or skips. The opt-in live smoke test returns without sending a request when not configured; see below.

| Local gate | Result |
|---|---|
| `:core:test` | 424/424 across 55 classes |
| `:core:jacocoTestReport` and `:core:jacocoTestCoverageVerification` | Line 94.98% (15,822/16,659); instructions 91.46% (112,528/123,039); branches 74.18% (9,023/12,163) |
| `:core:evalSavedSets` | No regressions; 65/71 shown counts correct (v6). This checks stored count stability. The startup and failed re-review behavior is tested separately. |
| `:app:testDebugUnitTest` | 246/246 across 32 classes including integration, robustness, request and Compose tests |
| `:app:assembleDebug` | 263,177,165 bytes (251.0 MiB), SHA-256 `41584077a70abab46bf2829679cc21253e4d2dc5706db5df1d7c357c93d61d64` |
| `:app:verify16KbAlignment` | Pass, 7 arm64 libraries |
| `:app:checkNoAgplDependencies` | Pass |
| `:app:checkNoRealMediaInRepo` | Pass |

## Pixel 9 installation and approved repair

Installed the verified debug build on the Pixel 9 at 2026-12-19 00:41:28 Pacific, without opening it during the repair. The installed APK checksum matched the build. The fresh backup matched the M_TRK8 snapshot, and the install alone changed no data. No queued uploads or unclaimed full recordings were pending.

The Dec 18 **11:02 PM** side squat (145) was the only set that changed from plate to body between backups. The set row matched the known-good snapshot except for `analysis_source`; all five complete rep rows (IDs 5713–5717) matched exactly. SQLite's backup API included the WAL. A conditional update on a fresh copy restored `MEASURED` → `PLATE_TRACKED` for this set only. The repair refused test copies with a modified or missing rep, changed pick, changed status or already-correct label. The checkpointed copy was staged in the stopped app's private directory, hash-checked and installed there with the original files backed up. No repair logic tied to this owner or set ID ships in the app.

Cold launch returned `Status: ok` (1523 ms). The same process was alive at verification with no crash or database error markers in the checked logs. After stopping the app and copying the data again, integrity and foreign-key checks passed. The **only** difference against the pre-install snapshot across 16 tables including SQLite sequences was that one source field. All 136 sets, 678 rep rows, 284 reports, Settings and the 638 regular-file names and sizes remained accounted for. No new review, usage entry or change to the repair markers. The existing failed report (293) still contains the earlier three-rep wording: the approved correction did not edit historical reports. Backups and replay notes: `scratch/m_plt8b/` outside the repository.

## Not run — manual steps

- **Live Gemini smoke / DEV-10:** no paid requests authorized for this milestone. The configured self-test also sends a model request. With owner approval, use Settings → Self-Test → Run Full 8-Point Self-Test; record camera binding, sustained fps, inference and cue results. With the smoke test key supplied via `FORMCOACH_GEMINI_API_KEY`, run `./gradlew :app:testDebugUnitTest --tests '*GeminiContractIntegrationTest.*Opt-in Live Gemini smoke test*' --rerun-tasks` and record latency and tokens from `app/build/reports/live_gemini_smoke_report.json`. No new live tokens, cost or model latency were measured. Test spend $0.
- **Emulator UI:** the local API 37 emulator reported `unauthorized`. Authorize a test emulator, disconnect personal devices, verify only the emulator shows as `device` in `adb devices`, then run `./gradlew :app:connectedDebugAndroidTest` and verify `FormCoachEmulatorEndToEndTest`.
- **Hardware workout:** no camera, counting or audio changes. To verify on a new workout after preflight, record a plate-visible set with uploads Never, restart and confirm the rep count, source and bar speeds stay unchanged, with no new review or charge. Restore the original upload policy. Under a separately approved review budget, queue a set offline and reconnect to allowed Wi-Fi; check it receives just one successful review.

## Limits and Section 19

This prevents a failed review from changing existing measurements. It does not recover an arbitrary old source from a saved plate pick; the single approved correction relied on matching historical data. It does not resolve network errors, change the separate Dec 18 10:55 PM 4-of-5 count, or enable squat lockout feedback. No new Section 19 dependencies or judgments on form. Live latency and cost under network failure remain unmeasured.
