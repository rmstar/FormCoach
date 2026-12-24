# ADR 6: Explicit Video Sampling Rate (`8/5 fps`) and Exact-Frame Phase Stills via Direct REST

Date: 2026-11-09

## Context

Gemini's video API defaults to sampling uploaded video at **1 frame per second** whenever `videoMetadata.fps` is omitted (`Section 0 #7`, `GEM-3`). A barbell rep lasts 1–3 s, and key faults such as early hip rise, bench bounce, or squat bottom depth unfold over 150–400 ms. At 1 fps, the model sees only one or two pictures per rep and misses fast biomechanical events completely.

Three additional constraints interact with video sampling:

1. **SDK surface gaps (`Section 0 #8`):** Client SDK wrappers often lag REST support for per-part `videoMetadata.fps`, per-part `mediaResolution.level`, `thinkingLevel`, `cacheControl`, and resumable Files API uploads. Silently falling back to 1 fps would break debrief accuracy.
2. **Spatial vs. temporal token budget (`Appendix E`):** At low media resolution, sampled video frames cost 70 tokens each—adequate for motion and rep timing, but too blurry to inspect subtle lumbar flexion, knee tracking, or hip-crease depth. High-resolution video costs 280 tokens/frame (4×), making a 60 s clip prohibitively expensive (~134k video tokens alone).
3. **Sync-frame keyframe error (`GEM-3`):** Extracting stills with `MediaMetadataRetriever.OPTION_CLOSEST_SYNC` snaps to the nearest H.264 I-frame (up to ~1 s away), landing completely off the squat bottom or deadlift liftoff.
4. **Perceived latency (`GEM-16`, `GEM-17`):** Lifters wait between sets for the spoken summary. Decoding full JSON before speaking delays feedback by 15–30 s.

## Decision

We will call the Gemini `v1beta` REST API directly via OkHttp (`RealGeminiClient`) rather than relying on an opaque SDK wrapper, with the following mandatory contract:

1. **Explicit video FPS on every video request (`GEM-3`):** We will always serialize `videoMetadata.fps` explicitly—default `8 fps` for clips ≤ 60 s and `5 fps` for 60–90 s clips (capped at 90 s)—at `MEDIA_RESOLUTION_LOW` (configurable in Settings).
2. **Exact-frame phase stills (`GEM-3`, `M_DEPTH2`, `M_DEPTH3`):** Alongside the video, we will extract 768 px JPEG stills at each rep's key phase instants (`setup_start`, `early_concentric`, `mid_point_or_bottom`, `lockout`) using `MediaMetadataRetriever.OPTION_CLOSEST` (never sync frames), explicitly tagged with their own phase labels, sent at `MEDIA_RESOLUTION_MEDIUM` (560 tokens each). On Files API uploads, `PhaseStillSelector` attaches up to `gemMaxPhaseStills` (default 24) stills regardless of video byte size, prioritizing every rep's bottom/midpoint frame first.
3. **Streaming summary-first structured output (`GEM-4`, `GEM-16`, `GEM-17`):** We will use `:streamGenerateContent?alt=sse` with a strict OpenAPI `responseSchema` whose first field is `summary`, `thinkingLevel = LOW` by default, and incremental SSE parsing (`StreamingSummaryExtractor`, filtering `thought: true` parts) so TTS speaks the 2-sentence summary as soon as it completes.
4. **Resumable Files API upload (`GEM-18`):** Clips above `gemFilesApiMinFileMb` upload via the resumable Files API rather than base64 inline payloads.

## Status

Accepted

## Consequences

- **Positive:** The vision model receives dense temporal motion (~8 fps) at low per-frame token cost plus crisp 768 px stills at exact biomechanical instants, keeping a typical 40–60 s review in the 31k–55k input-token band.
- **Positive:** Direct REST control made it straightforward to adopt `cacheControl: OFF` ([ADR 12](./0012-single-copy-system-prompt-and-cache-write-opt-out.md)), `mediaResolution`, resumable Files API uploads, and golden-request contract tests without waiting on SDK updates.
- **Positive:** Streaming the `summary` field cuts perceived wait time by ~10–25 s compared to waiting for the complete JSON payload.
- **Negative:** Maintaining raw JSON payload builders, SSE stream parsers, and Files API upload state in `RealGeminiClient` requires careful golden-request and schema-repair testing whenever Google updates `v1beta` fields.
- **Negative:** `OPTION_CLOSEST` frame decoding is noticeably slower on-device than sync-frame decoding (though fast enough for ≤ 24 stills per set), and attaching 20–24 stills adds ~11k–13k tokens (~\$0.045–\$0.055 uncached on Carbon).

## References

- [PRD Sections 0 #7, 9.1 (`GEM-3`, `GEM-4`, `GEM-16`, `GEM-17`, `GEM-18`), Appendix E](../PRD.md)
- [GeminiClient.kt](../../app/src/main/java/com/example/formcoach/gemini/GeminiClient.kt)
- [GeminiContract.kt](../../core/src/main/kotlin/com/example/formcoach/core/gemini/GeminiContract.kt)
- [VideoProcessor.kt](../../app/src/main/java/com/example/formcoach/pipeline/VideoProcessor.kt)
- Milestones [M1](../milestones/M1.md), [M_DEPTH2](../milestones/M_DEPTH2.md), [M_DEPTH3](../milestones/M_DEPTH3.md)
