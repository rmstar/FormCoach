# M_FB1 — Adaptive cue muting & AI deprioritization from thumbs-down feedback

Owner authorized `M_PLT9`, `M_PSZ2`, `M_FRM2`, and `M_FB1` in order on Dec 22, 2026. Closes the backlog item in `docs/TODO.md`. **No Room database migration**, phone install, or historical data rewrite in this build (`0` existing `feedback` rows on the Pixel 9 as of Dec 22, so current behavior is 100% unchanged until the lifter taps thumbs down).

**Requirements:** CUE-12, GEM-2, GEM-11, CUE-7, Section 0 #3

## What was built

- **Named Settings thresholds (`core/.../config/Thresholds.kt`, under *Cue Engine*):** `cueMuteMinThumbsDown` (default `2.0`; `0` disables muting while keeping AI deprioritization counts) and `cueMuteLookbackDays` (default `30.0`; `0` disables both).
- **Pure-Kotlin policy (`core/.../cues/FeedbackCuePolicy.kt`):** Evaluates per-`(lift, faultId)` feedback records within the lookback window, ignoring blank fault IDs and `OVERALL_REPORT`. Counts thumbs-down strictly after both the latest thumbs-up and any per-`(lift, faultId)` unmute timestamp.
- **Spoken cue suppression (`core/.../cues/CueArbiter.kt`, `core/.../live/LiveCoachingSession.kt`):** Optional `mutedFaultIds: Set<String> = emptySet()` suppresses muted setup, eccentric, and between-rep spoken cues (logged with `suppressedReason = "muted_by_user_feedback"`, no `"Good."` praise when only muted faults fired). Rep counting, failed-rep handling, safety flags, unmuted faults, and rep-card text are unchanged.
- **AI debrief prompt deprioritization (`GeminiContract.kt`, `GeminiClient.kt`, `OfflinePosePass.kt`):** When a lift has `≥ 1` recent thumbs-down since the latest thumbs-up/unmute, appends one compact line (`"Lifter feedback: recently marked these fault IDs inaccurate on this lift: ... Deprioritize them and report them only if clearly visible in the video."`). Omitted completely when empty, preserving `M_COST1` token counts (`18,298` input tokens on the synthetic smoke test — byte-for-byte identical to `M_PLT9` and `M_FRM2`).
- **Persistence & Settings UI (`Entities.kt`, `FormCoachDao.kt`, `SettingsRepository.kt`, `FormCoachViewModel.kt`, `FormCoachApp.kt`):**
  - Joins existing `feedback → coach_reports → sets` via `FeedbackWithLiftRow` (zero DB schema change).
  - Stores unmute timestamps in DataStore (`KEY_CUE_UNMUTED_AT_JSON`) so **raw `feedback` rows are preserved** for future training/evaluation data (`clearAllSettingsAndKeys` clears the map alongside other settings).
  - Adds a plain-English **Muted Voice Cues** card in Settings listing each muted cue (human-readable lift name + fault title + thumbs-down count) with **Unmute** and **Unmute All** buttons (or `"No voice cues are currently muted."` when empty).
- **Backlog updated (`docs/TODO.md`):** Marked the adaptive cue muting item complete.

## Verification

- **Unit & Robolectric tests:**
  - `FeedbackCuePolicyTest`: threshold counts (`1` deprioritized only, `2` muted), `0`-disable switches, 30-day expiry, newer thumbs-up reset, unmute cutoff, lift scoping, `OVERALL_REPORT`/blank exclusion, `CueArbiter` setup/eccentric/between-rep muting & unmuted fallback, `LiveCoachingSession` end-to-end (`OP-1` suppressed, 2/2 reps counted), prompt omission when empty & line when non-empty, Settings `DESCRIPTORS` round-trip.
  - `AdaptiveCueMutingRobolectricTest`: real Room `feedback → coach_reports → sets` JOIN, `OfflinePosePass` attaching `deprioritizedFaultIds` to `DebriefRequest`, `unmuteCue` and `unmuteAllCues` preserving raw `feedback` rows, and `clearAllSettingsAndKeys`.
- **Mutation checks:** **6/6** caught by assertions, `byte-identical restore=True`.
- **All eight local Section 15.2 gates (`--rerun-tasks --no-daemon`, `3m 43s`):**

| Gate | Result |
|---|---|
| `:core:test` | 447/447 |
| `:core:jacocoTestReport` + `:core:jacocoTestCoverageVerification` | LINE 16487/17332 (95.12%) |
| `:core:evalSavedSets` | v6 65/71 shown counts right, zero regressions |
| `:app:testDebugUnitTest` | 256/256, including Robolectric |
| `:app:assembleDebug` | 263,324,621 bytes, SHA-256 `b231ab98cbe2782dd51ccd7fb708ed39d0bc855c676b0a838fbab3a05edfb6e1` |
| `:app:verify16KbAlignment` | Pass, 7 arm64 libraries |
| `:app:checkNoAgplDependencies` | Pass |
| `:app:checkNoRealMediaInRepo` | Pass |

- **Synthetic live-service smoke test:** Synthetic 5 s clip, `gemini-4-carbon` at `8 fps`, capped at `4,096` output tokens; `valid=True`. Tokens: `18,298` in, `591` out, `0` thinking, `0` cached. Latency: `27,757 ms`. Estimated cost: **`$0.085012`**. No personal media sent.

## Not run / Section 19

- **Not run:** Physical phone UI check tapping thumbs down twice on an issue, opening Settings → *Muted Voice Cues*, and tapping *Unmute* (deferred until the owner approves installing the combined build).
- **Section 19 / limits:** Uses the report's `created_at` timestamp (because `FeedbackEntity` does not store a separate feedback timestamp column, avoiding a Room migration). Re-analyzing a set creates a new report; tapping thumbs down twice on two separate reports for the same lift and fault within 30 days triggers muting.
