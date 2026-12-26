# ADR 17: Calibrated Hybrid Debrief Prompt and Allowlisted Candidate Flags

Date: 2026-12-25

## Context

FormCoach previously sent the full on-device kinematic JSON (`bar_path_cm`, raw `key_angles`, and every deterministic rule's `fault_flags`) to Gemini alongside an authoritative `GROUND TRUTH RULE` instructing the model that the kinematic JSON was authoritative and must never be contradicted.

When Stage 1 blind per-rep human fault labelling was completed across all **22 benchmark sets** (`14` fault-bearing test sets with `18` scorable catalog fault positives and `4` clean sets, plus `8` clean holdout sets: `234` scorable cells and `12` clean sets total), scoring revealed two systemic causes of cloud false positives:

1. **Noisy on-device rules amplified by the authoritative `GROUND TRUTH RULE`:** Across the 22 labelled sets, the on-device heuristic rules produced `9` true positives vs `45` false positives (`16.7%` precision; `20.0%` after disabling `SQ-1`/`SQ-4`/`SQ-6` in [ADR 13](./0013-suppress-unreliable-on-device-squat-depth-heels-and-lockout-checks.md)). Only three rules maintained `100%` precision across all 22 sets: `BP-6` (`3 TP / 0 FP`), `SQ-3` (`1 TP / 0 FP`), and `DL-7` (`1 TP / 0 FP` on scorable cells). Sixteen rules had `0%` precision, and `DL-10` ("leaned back past vertical at lockout") fired falsely on `4/5` clean holdout deadlifts (`20.0%` precision). Because the prompt forbade contradicting measured flags, `70–86%` of cloud model false positives were echoed directly from phone `fault_flags`.
2. **Verbose JSON & SSB visual priming:** Sending raw `bar_path_cm` polylines and `key_angles` added ~`5.8k` input tokens per review and leaked noisy joint angles even when rules were off. In addition, the coaching guide's `SQ-12` bullet (*"Especially common on SSB squats"*) primed cloud models to misread the natural forward-pitched torso posture of clean Safety Squat Bar (`BOX_SSB`) box squats as upper-back collapse (`3/3` visual false positives on stored Carbon reviews; `SQ-2`/`SQ-12` on `5/5` box squats under `PROD_CURRENT`).

Three approaches were evaluated head-to-head on `gemini-helium`:

- **Pure blind video (`BLIND_VIDEO`, 14 sets):** Lifted precision from `31.2%` to `75.0%` (`4/4` clean sets kept clean), but recall collapsed from `55.6%` to `16.7%` because `70 tok/frame` `LOW`-resolution video missed fine wrist angles (`BP-6`: `0/4` blind vs `3/3` / `100%` precision when hinted).
- **Current production prompt (`PROD_CURRENT LOW`, all 22 sets):** `21/22` valid (`1` mid-stream `150 s` timeout at `69k` input tokens), `9 TP / 28 FP / 9 FN` (`24.3%` precision, `50.0%` recall, `32.7%` F1), only `1/11` (`9%`) clean sets kept clean, `18.4 s` median total latency (`14.1 s` TTFS), `51,874` avg input tokens, `$0.0941/set`.
- **Calibrated hybrid prompt (`CALIBRATED_HYBRID LOW`, all 22 sets):** `22/22` valid (`0` busy errors), `21/22` exact reps, `22/22` true lift, `5 TP / 2 FP / 13 FN` (**`71.4%` precision**, `27.8%` recall, **`40.0%` F1**), **`11/12` (`92%`)** clean sets kept clean (`8/8` on the clean holdout with `0` scorable FPs, `0/5` SSB `SQ-12` FPs), **`13.0 s`** median total latency (`11.2 s` TTFS, `-29%`), `46,123` avg input tokens (`-5,751`), **`$0.0830/set`** (`-12%`). At `MEDIUM` thinking (`41.4%` F1, `22/22` reps), extra reasoning added `3` FPs (`54.5%` precision, `8/12` clean sets clean), `58%` higher latency (`20.5 s`), and `18%` higher cost (`$0.0983/set`).

## Decision

We will adopt the calibrated hybrid debrief prompt and compact kinematic wire format (`gemCalibratedHybridPromptEnabled = 1.0`, surfaced in Settings under Gemini & Storage) as the default for post-set Gemini debriefs:

1. **Separate Room persistence from the Gemini wire JSON:** Keep `KinematicSetPayload` / `KinematicRepPayload` intact for Room database storage, bar-path overlays, History, and Trends, and add `KinematicJsonBuilder.buildDebriefJsonString(...)` for the Gemini request payload.
2. **Compact kinematic wire JSON with allowlisted `candidate_flags`:** When `gemCalibratedHybridPromptEnabled` is enabled, omit `bar_path_cm`, raw `key_angles`, and unfiltered `fault_flags` from the Gemini JSON; retain rep timing, durations, ROM, horizontal bar deviation, peak/mean concentric velocity, hip-shoulder rise ratio, `not_evaluated`, and `candidate_flags` filtered strictly to the `100%`-precision allowlist (`BP-6`, `SQ-3`, `DL-7`, plus `SQ-1` and `squat_depth_relative_to_knee_cm` only when a developer explicitly enables `sq1PhoneDepthEnabled`). Omit `candidate_flags` on reps with none.
3. **Visual Verification Rule & clean-set silence (`CUE-7`):** Replace the authoritative `GROUND TRUTH RULE` with a `VISUAL VERIFICATION RULE` instructing Gemini that timing, ROM, and velocity are authoritative for quantitative metrics while `candidate_flags` are hints to verify visually (except unobstructed `BP-6` wrist-extension candidates), and explicitly allowing `0 to 3` issues (`issues: []` on clean sets).
4. **SSB / Box-Squat `SQ-12` visual guard:** Update the Back Squat biomechanics guide so stable forward torso pitch on Safety Squat Bar (`SSB` / `BOX_SSB`) and box squats is not flagged as `SQ-12` unless the upper back visibly collapses dynamically during ascent.
5. **Reversible Settings toggle:** Preserve the legacy full-JSON prompt and `GROUND TRUTH RULE` when `gemCalibratedHybridPromptEnabled` is set to `0.0` in Settings for A/B comparison and debugging.

## Status

Accepted

## Consequences

- **Positive:** Cuts cloud debrief false positives by `93%` (`28 → 2` across all 22 benchmark sets), raises precision from `24.3%` to `71.4%` (`+47.1 pts`), raises combined 22-set Fault F1 from `32.7%` to `40.0%`, keeps `11/12` (`92%`) clean sets clean (`8/8` on the holdout), and eliminates SSB `SQ-12` visual false positives (`0/5`).
- **Positive:** Trims ~`5.8k` input tokens per review, cutting `gemini-helium LOW` median total latency by `29%` (`18.4 s → 13.0 s`, TTFS `14.1 s → 11.2 s`), reducing cost by `12%` (`$0.0941 → $0.0830/set`), and avoiding long-payload stream timeouts.
- **Positive:** Preserves full bar paths, joint angles, and rule evaluations in Room so UI overlays, Trends, and offline corpus exports lose zero data.
- **Negative:** Fault recall on subtle visual errors drops from `50.0%` to `27.8%` (`13` FNs across 14 sets) because noisy phone heuristics are no longer echoed and `LOW`-resolution video misses fine geometry (such as subtle overhead front-rack elbow angle or mild deadlift lockout lean-back). This trade-off directly honors `CUE-7` (*prefer correctness and silence over false corrections*).
- **Operational:** Future recall gains should come from Stage 3/4 (expanding human-labelled sets, recalibrating individual rules against labelled data, or fine-tuned/on-device classifiers per [ADR 15](./0015-four-stage-roadmap-to-distilled-on-device-form-review.md)) rather than re-enabling low-precision heuristics in the debrief prompt.

## References

- [ADR 1 — Hybrid on-device live and cloud post-set architecture](./0001-hybrid-on-device-live-and-cloud-post-set-architecture.md)
- [ADR 12 — Single-copy system prompt and cache-write opt-out](./0012-single-copy-system-prompt-and-cache-write-opt-out.md)
- [ADR 13 — Suppress unreliable on-device squat depth, heel-lift, and lockout checks](./0013-suppress-unreliable-on-device-squat-depth-heels-and-lockout-checks.md)
- [ADR 15 — Four-stage roadmap to distilled on-device form review](./0015-four-stage-roadmap-to-distilled-on-device-form-review.md)
- [ADR 16 — Promote `gemini-helium` as the default post-set debrief model](./0016-promote-gemini-helium-as-default-debrief-model.md)
- [PRD `GEM-2`, `GEM-19`, `CUE-7`, Section 0 #3](../PRD.md)
- [Milestone `M_HYBRID1`](../milestones/M_HYBRID1.md)
- `core/src/main/kotlin/com/example/formcoach/core/config/Thresholds.kt`
- `core/src/main/kotlin/com/example/formcoach/core/gemini/KinematicJsonBuilder.kt`
- `core/src/main/kotlin/com/example/formcoach/core/gemini/GeminiContract.kt`
- `app/src/main/java/com/example/formcoach/gemini/GeminiClient.kt`
- `app/src/main/java/com/example/formcoach/pipeline/OfflinePosePass.kt`
