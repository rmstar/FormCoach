# ADR 19: Suppress Unreliable On-Device Squat Lateral Hip-Shift Check (`SQ-11`) by Default

Date: 2026-12-26

## Context

In `FRONT_REAR` (straight-ahead or straight-behind) back-squat recordings, `RulesEngine` previously evaluated `SQ-11` (2D lateral hip shift) on-device by taking the peak single-frame signed pelvis-minus-ankle horizontal offset relative to standing (`Geometry.frontLateralHipShiftCm`, threshold `sq11MaxLateralHipShiftCm = 3.5 cm`).

Auditing real gym recordings against independent multimodal video reviews (`M_HYBRID1`, [ADR 17](./0017-calibrated-hybrid-debrief-prompt-and-candidate-flags.md)) and frame-by-frame BlazePose landmark overlays (Dec 25, 2026 workout `sets 159` and `162`) revealed two compounding MediaPipe BlazePose failure modes that violate `CUE-7` (prefer correctness and silence over false corrections):

1. **False-positive rate across historical recordings:** On-device `SQ-11` fired on **75 of 104 (72%)** counted rear-view back-squat reps across **23 of 25 sets**, producing physically implausible peaks up to `+21.86 cm` and `−27.22 cm` and flipping sign from `+8.30 cm` (left) to `−6.05 cm` (right) inside the same 3-rep set (`set 162`).
2. **Single-frame ankle-collapse / left-right swap spikes:** At the bottom of a rear-view squat, BlazePose momentarily collapsed ankle span (e.g. `−144 px → −48 px` or `−22 px`) or swapped left and right ankles (`+104 px`) while reporting `0.92–0.99` visibility. Taking `maxBy { abs }` turned centered reps (median `−0.77 cm` on `set 159` rep 1; `+0.74 cm` on `set 162` rep 3) into `+12.30 cm` and `−6.05 cm` alarms.
3. **Sustained rear-view hip-dot drift at depth:** Even after taking the median across the bottom/ascent window, `set 159` rep 2 (`+4.69 cm`) and `set 162` rep 1 (`+5.39 cm`) still exceeded `3.5 cm` because BlazePose systematically pulled both hip dots toward the outer edge of the waistband at depth, compounded by `−3.55 cm` / `−6.72 cm` off-center standing baseline offsets. Independent video review (`gemini-helium`) reported centered hips on both sets.

Because `M_CUE3` simultaneously wires explicit left/right directional coaching cues (e.g. *"Push harder through your right foot, hips shifted left"*), firing a directional correction on a false-positive measurement would actively cue the lifter to load unevenly.

We considered hardening on-device `SQ-11` instead (median aggregation, ankle-span collapse rejection, and raising the threshold to `6–7 cm`), but rejected keeping it on by default because sustained bottom hip-dot drift already reached `+5.4 cm` on centered squats, mirroring the waistband bias documented for `SQ-1`, `SQ-4`, and `SQ-6` in [ADR 13](./0013-suppress-unreliable-on-device-squat-depth-heels-and-lockout-checks.md).

## Decision

We will disable on-device squat lateral hip-shift (`SQ-11`) evaluation by default via a named Settings threshold `sq11PhoneHipShiftEnabled = 0.0` (surfaced under **Back Squat** in `ThresholdConfig`, `1.0` opts back in), mirroring [ADR 13](./0013-suppress-unreliable-on-device-squat-depth-heels-and-lockout-checks.md):

- When `phoneMeasuresSquatHipShift` is `false` on a `FRONT_REAR` back squat, `RulesEngine` records `SQ-11:hip_shift_not_measured` (`SquatHipShiftNotMeasured.ENTRY`) under `not_evaluated` and emits neither a `SQ-11` fault nor a live cue.
- `FaultEvidenceCalculator` suppresses pose-derived `SQ-11` overlays (including legacy stored non-visual-only overlays) when `phoneMeasuresSquatHipShift` is `false`.
- `GeminiDynamicPromptBuilder` informs the post-set multimodal review (`SQUAT_HIP_SHIFT_NOT_MEASURED_LINE`) that the phone did not measure `SQ-11`, instructing it to judge hip shift visually when filmed from front/back and always state the lifter's **LEFT** or **RIGHT** side in both `title` and `correction_cue`.
- Directional wiring in `CueLibrary`, `FaultDisplayNames`, `CueArbiter`, `LiveCoachingSession`, `RepAnnotationBuilder`, `NextSetFocusBuilder`, `VideoIssueTargets`, and the Review UI remains active for all `SQ-11`, `OP-8`, and `BP-8` issues (whether AI-detected with explicit `left`/`right` wording or measured when a user opts into `sq11PhoneHipShiftEnabled = 1.0`).

[ADR 13](./0013-suppress-unreliable-on-device-squat-depth-heels-and-lockout-checks.md) remains Accepted and unchanged; this ADR extends the same precision-over-recall (`CUE-7`) pattern to `SQ-11`.

## Status

Accepted

## Consequences

- **Positive:** Eliminates the `72%` rear-view `SQ-11` false-alarm rate and prevents false left/right directional audio cues from skewing the lifter's balance under load. Preserves explicit left/right direction whenever Gemini spots a real hip shift visually or when a user opts into the on-device toggle.
- **Negative:** No real-time between-rep `SQ-11` voice cue fires while `sq11PhoneHipShiftEnabled` is `0.0`; hip-shift feedback is delivered post-set by the cloud video review when filmed from straight in front or behind.
- **Operational / Reversible:** Requires no Room schema migration. Developers and future calibration benchmarks (once Part 3's rear-view squats are human-labelled) can re-enable `sq11PhoneHipShiftEnabled = 1.0` in Settings without rebuilding. Re-enabling on-device `SQ-11` by default will require either a reliable pose backend or a Stage 4 on-device classifier ([ADR 15](./0015-four-stage-roadmap-to-distilled-on-device-form-review.md)) validated against human labels.

## References

- [ADR 13: Suppress unreliable on-device squat depth, heel-lift, and lockout checks](./0013-suppress-unreliable-on-device-squat-depth-heels-and-lockout-checks.md)
- [ADR 15: Four-stage roadmap to distilled on-device form review](./0015-four-stage-roadmap-to-distilled-on-device-form-review.md)
- [ADR 17: Calibrated hybrid debrief prompt and candidate flags](./0017-calibrated-hybrid-debrief-prompt-and-candidate-flags.md)
- [Milestone `M_CUE3`](../milestones/M_CUE3.md)
- `core/src/main/kotlin/com/example/formcoach/core/config/Thresholds.kt` (`sq11PhoneHipShiftEnabled`)
- `core/src/main/kotlin/com/example/formcoach/core/rules/RulesEngine.kt` (`SquatHipShiftNotMeasured`)
