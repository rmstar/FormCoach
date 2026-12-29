# ADR 23: Clean-Playback-First Video Tab with Opt-In Overlays and Side-by-Side Phase Comparison

Date: 2026-12-28

## Context

Owner review of `PostSetReviewScreen` (`M_UX4`) identified two recurring usability issues on the `Video` tab and `Set Review` flow:

1. **Always-on overlays obscure the lift:** `SnippetVideoPlayer` defaulted `showSkeletonOverlay = true` and rendered `RepAnnotationOverlay` unconditionally whenever a fault row was tapped. On real gym recordings, stick-figure lines, arrows, and trails crowded the barbell and torso before the lifter had simply watched the rep cleanly.
2. **Duplicated correction cues:** The `Form checks` card on the `Video` tab repeated the full green `"Correction cue:"` pill that already lives on the `Coach` tab, pushing playback controls and rep clips further down the screen.
3. **Comparing two reps without a second video decoder:** Lifters frequently want to inspect how a faulted rep differed from their best/reference rep at a specific moment (`Setup`, `Bottom`/`Knee`/`Mid`, `Lockout`). Running two synchronized `ExoPlayer` instances inside a modal sheet adds hardware-decoder contention, frame-drift jitter, and battery overhead on Android devices.
4. **Distorted horizontal speed bars:** Inline horizontal bar rows and `0.12f` minimum bar floors compressed or distorted visual velocity ratios between reps in `Details`.

## Decision

We will move `PostSetReviewScreen` to the Editorial Minimal light theme ([ADR 21](./0021-editorial-minimal-light-shell-and-dark-capture-boundary.md), keeping `PlatePickerDialog` dark over video) and adopt clean-playback-first review in `M_UX4`, with zero Room schema changes (`SCHEMA_VERSION = 13`) and zero new Gradle dependencies:

1. **Clean default playback with collapsed opt-in overlays (`OVL-2`, `OVL-4`, `OVL-7`, `OVL-8`):** Default both `showSkeletonOverlay` and `showIssueOverlays` to `false` inside `SnippetVideoPlayer`. Tapping a `Form checks` row jumps playback to the stored fault moment (`REC-4`) and updates the evidence caption/metrics **without** drawing over the video. Keep skeleton, issue drawings (`OVL-7`/`OVL-8`), reference ghost (`OVL-4`), and the color legend inside a collapsed **Overlays** card (`btn_toggle_overlays`), continuing to honor all camera-angle and `DPT-4` squat-depth gates when enabled. Live recording/framing overlays (`OVL-1`) are unchanged.
2. **Evidence-only `Form checks` index:** Remove the duplicated green `"Correction cue:"` pill from the `Video` tab's `Form checks` card so each row acts as a compact index (observation, reps, clip timestamp or phase label for visual-only issues, brief viewing prompt). Actionable cues remain on the `Coach` tab, led by a single cobalt **Next set** hero card with a direct `See rep N · m:ss.s` jump.
3. **Side-by-side phase comparison via exact `OPTION_CLOSEST` stills:** Add pure-Kotlin `RepPhaseComparisonSelector` (`:core`) to pair two counted reps (preferring `RepEntity.isReference`, otherwise the fastest distinct rep) at `Setup`, `Bottom` (squat/bench) / `Knee` (deadlift) / `Mid` (OHP), and `Lockout`, converting canonical `t_rec` timestamps (`REC-4`, [ADR 3](./0003-canonical-raw-time-base-and-upload-format-recording.md)) by subtracting `trimmedStartMs.coerceAtLeast(0L)` clamped to `>= 0L`. Omit `Compare with rep K` whenever fewer than two counted reps have valid `PhaseTimestamps` or no local video exists. Render two equal uncropped (`ContentScale.Fit`) frames inside `RepPhaseCompareSheet` using existing `VideoFrameBitmapCache` with `MediaMetadataRetriever.OPTION_CLOSEST` ([ADR 6](./0006-explicit-video-fps-and-exact-frame-phase-stills-via-rest.md), zero extra `ExoPlayer` decoders), placing captions strictly outside (below) both frames.
4. **Honest unavailable-video state & shared zero-baseline speed chart:** When local video is missing/deleted/expired, render `VideoUnavailableCard` explaining that metrics and coaching notes remain saved (omitting `Compare with rep K` and manual plate pick). In `Details`, render `RepSpeedColumnChart` from a strict `0.00 m/s` baseline (`meanVelocityMpS / maxVel`, no artificial floor or inline bar text), omitting speed loss on single-rep sets, and render `RepDepthOffsetStrip` only when `thresholds.phoneMeasuresSquatDepth` is enabled (`DPT-4`).

## Status

Accepted

*(Updates default `OVL-2` / `OVL-7` playback behavior in `docs/PRD.md` without superseding any prior accepted ADR; live `OVL-1`, [ADR 3](./0003-canonical-raw-time-base-and-upload-format-recording.md), [ADR 6](./0006-explicit-video-fps-and-exact-frame-phase-stills-via-rest.md), and [ADR 13](./0013-suppress-unreliable-on-device-squat-depth-heels-and-lockout-checks.md) remain intact.)*

## Consequences

- **Positive:** Lifters see an unobstructed view of their lift on first load while retaining one-tap access to every analytical overlay (`OVL-4`, `OVL-7`, `OVL-8`) when digging deeper.
- **Positive:** `OPTION_CLOSEST` stills avoid dual-decoder contention and guarantee exact frame-aligned phase comparisons across all devices using existing `VideoFrameBitmapCache` and `t_rec` timestamps.
- **Positive:** Single source of truth for correction cues (`Coach` tab) eliminates duplicated copy and cuts scroll depth on the `Video` tab.
- **Negative:** Users who prefer always-on skeleton or fault drawings during playback must expand **Overlays** and opt in once per review visit.
- **Negative:** Decoding `OPTION_CLOSEST` stills on demand is slightly slower than `OPTION_CLOSEST_SYNC` on first tap (mitigated by `VideoFrameBitmapCache` and async decoding at `maxDimPx = 640`).

## References

- [PRD Section 10 (`OVL-1`, `OVL-2`, `OVL-4`, `OVL-7`, `OVL-8`) and Section 11 (`UI-REVIEW`)](../PRD.md)
- [ADR 3](./0003-canonical-raw-time-base-and-upload-format-recording.md), [ADR 6](./0006-explicit-video-fps-and-exact-frame-phase-stills-via-rest.md), [ADR 13](./0013-suppress-unreliable-on-device-squat-depth-heels-and-lockout-checks.md), [ADR 21](./0021-editorial-minimal-light-shell-and-dark-capture-boundary.md)
- `core/src/main/kotlin/com/example/formcoach/core/overlay/RepPhaseComparisonSelector.kt`
- `app/src/main/java/com/example/formcoach/ui/SnippetVideoPlayer.kt`
- `app/src/main/java/com/example/formcoach/ui/review/` (`RepPhaseCompareSheet`, `RepSpeedColumnChart`, `NextSetHeroCard`)
- Milestone [M_UX4](../milestones/M_UX4.md)
