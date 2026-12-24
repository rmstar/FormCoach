# ADR 13: Suppress Unreliable On-Device Squat Depth, Heel-Lift, and Lockout Checks (`"Not Measured"`)

Date: 2026-12-17 (extended 2026-12-18)

## Context

FormCoach's core product rule (`CUE-7`, `Section 0 #10`) prefers correctness and silence over false corrections. Controlled real-gym evaluation across 47+ saved back squat sets—including 18 owner-labelled depth sets and 2 deliberate bent-knee lockout sets—demonstrated that three MediaPipe-derived on-device squat rules generated systematic false positives:

1. **Squat depth (`SQ-1`):** BlazePose places the hip landmark on the lifter's waistband rather than the anatomical hip joint (7–19 cm above the knee even at parallel), and from the side a 45 cm bumper occludes the hips for 0.6–0.8 s at the bottom. Across 12 owner-judged sets (47 reps), the phone flagged **37 of 41 passed reps** and all 6 of the reps where hip and knee had full visibility throughout the bottom. Worse, passing those erroneous phone depth numbers in the kinematic JSON caused Gemini to echo false depth criticism (`source = "measured"`). Meanwhile, fast cloud still-image judges (Flash/Hydrogen) took ≥ 2.7 s (exceeding the 1.5 s between-rep window) and failed accuracy targets.
2. **Heel lift (`SQ-4`):** Under rack/plate occlusion, MediaPipe foot landmarks drift upward onto the shin while reporting 0.86–0.97 visibility, triggering false `"Heels down"` cues on flat shoes and crossing the 2 cm limit on 17 of 162 standing rest windows.
3. **Soft lockout (`SQ-6`):** Fixed `< 165°` hip/knee gating fired on 43 of 171 saved squat reps because 12 of 36 sets already measured `< 165°` standing before rep 1, and `rep.frames.takeLast(5)` evaluated before the lifter finished standing up. Subsequent testing on deliberate bent-knee squats (Dec 18) showed that even a relative `≥ 8°` angle rule missed both well-tracked bent transitions from behind (`+0.21°`, `-2.29°`), and bar/shoulder height heuristics overlapped normal sets.
4. **Occluded mid-rep live cues:** Because the pre-set `FormCueGate` settled before rep 1, side-view squats whose pose coverage dropped to 27–67% during reps continued firing live form cues.

## Decision

We will disable on-device evaluation of `SQ-1`, `SQ-4`, and `SQ-6` by default via named Settings switches, add a per-rep pose-visibility gate for live cues, and delegate squat depth visually to post-set side-view AI review (`DPT-1`..`DPT-6`, Section 7.2.2):

1. **Default-off named switches (`Section 0 #3`):** We will default `sq1PhoneDepthEnabled = 0.0`, `sq4PhoneHeelsEnabled = 0.0`, and `sq6PhoneLockoutEnabled = 0.0` in `ThresholdConfig` (all re-enableable in Settings for future experiments). While off, `RulesEngine` records `SQ-1:depth_not_measured`, `SQ-4:heels_not_measured`, and `SQ-6:lockout_not_measured`, suppresses live cues, drawings, knee-height depth lines, Trends depth charts, and unearned `"Good."` praise (`DPT-5`, keeping `"Better."`), and labels rep cards `"Depth: not measured"` / `"Heels & stand tall: not measured"` with `"No flags"` instead of `"Clean rep"`.
2. **Unbiased visual depth review (`DPT-3`, `DPT-6`, `M_DEPTH3`):** We will withhold phone depth numbers and `SQ-1`/`SQ-4`/`SQ-6` flags from the Gemini request, explicitly send the lifter's depth standard (`Parallel` vs. `Competition`), attach exact-frame bottom stills via `PhaseStillSelector`, forbid depth praise, display amber `"Depth: high (AI review)"` on side/oblique rep cards when a real visual AI review flags `SQ-1`, and show a plain camera-angle notice on front/rear squats where depth cannot be judged.
3. **Per-rep live visibility gate (`CUE-7`, `M_CUE2`):** Before speaking any between-rep or Mode B eccentric cue, `LiveCoachingSession` will require raw-frame pose coverage ≥ `liveCueMinRepPoseSeenFraction` (default `0.80`) across the rep while keeping rep counting uninterrupted.
4. **Adaptive user-driven muting (`CUE-12`, `M_FB1`):** For remaining live cues, repeated thumbs-down feedback (`≥ cueMuteMinThumbsDown` within `cueMuteLookbackDays`) automatically mutes that `(lift, faultId)` live cue and asks Gemini to deprioritize it, with reversible unmute controls in Settings.

## Status

Accepted

## Consequences

- **Positive:** Eliminates 100% of false on-device `"Sit deeper"`, `"Heels down"`, and `"Stand all the way up"` spoken cues and stops Gemini from echoing erroneous phone depth/lockout measurements.
- **Positive:** On side-view planned-depth squats, unbiased Gemini review caught 5/5 clearly high reps with 0/24 false highs on parallel sets; per-rep pose gating cut noisy side-squat live cues from 72 to 47 across 47 replayed sets.
- **Positive:** Existing saved sets retain their historical records until explicitly re-analyzed or re-measured, and switches allow clean A/B testing if a better on-device pose or distilled depth model is added later.
- **Negative:** Lifters receive no live spoken depth cue during squats and no automated depth check at all when filming from behind (the most reliable angle for live body rep counting, creating an explicit filming trade-off documented in the framing guidance).
- **Negative:** At default `LOW`/0-thinking settings, Gemini still misses many borderline slightly-above-parallel side squats (`1/6` vs. `6/6` under `MEDIUM` thinking), preferring silence over false highs.
- **Negative:** Rep cards and live sessions issue less positive reinforcement (`"Good."` is suppressed on squats while checks are unmeasured).

## References

- [PRD Sections 7.2, 7.2.1 (`DPT-1`..`DPT-6`), 7.2.2, 8 (`CUE-6`, `CUE-7`, `CUE-12`)](../PRD.md)
- [RulesEngine.kt](../../core/src/main/kotlin/com/example/formcoach/core/rules/RulesEngine.kt)
- [FormCueGate.kt](../../core/src/main/kotlin/com/example/formcoach/core/live/FormCueGate.kt)
- [FeedbackCuePolicy.kt](../../core/src/main/kotlin/com/example/formcoach/core/cues/FeedbackCuePolicy.kt)
- Milestones [M_DEPTH1](../milestones/M_DEPTH1.md), [M_DEPTH2](../milestones/M_DEPTH2.md), [M_DEPTH3](../milestones/M_DEPTH3.md), [M_CUE2](../milestones/M_CUE2.md), [M_FB1](../milestones/M_FB1.md)
