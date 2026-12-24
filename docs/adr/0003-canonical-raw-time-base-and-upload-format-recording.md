# ADR 3: Canonical Raw-Recording Time Base (`t_rec`), Upload-Format Recording, and Sync-Frame Trimming

Date: 2026-11-08

## Context

A solo lifter starts recording at the tripod, walks to the barbell, sets up, performs the set, walks back, and stops recording. Recordings routinely contain 5–90 s of walk-in and walk-out footage (`REC-1`), and multiple consumers address timestamps within the set: live pose frames, `cue_logs`, offline pose passes, Room rep/fault records, phase stills, Gemini prompt/response timestamps, and snippet video cuts.

Three technical forces are in tension:

1. **Timestamp drift and off-by-trim bugs:** If some artifacts store clip-relative timestamps (`t_clip`) and others store raw recording timestamps (`t_rec`), changing the trim window or re-running localization breaks phase stills, overlays, and review snippets. Additionally, CameraX `ImageAnalysis` begins emitting pose frames ~180–340 ms before `VideoCapture` writes MP4 frame 0 (`CAM-5`).
2. **Post-set debrief latency vs. playback quality (`GEM-18`):** CameraX's `Recorder` defaults to device `EncoderProfiles` bitrates (~10–14 Mbps at 720p, ~14–20 Mbps at 1080p), producing ~120 MB for a 60 s clip and 48–192 s of uplink wait. Transcoding a 1080p recording to a smaller proxy after the set serializes a 6–30 s decode→scale→encode pass directly inside the lifter's rest window. Meanwhile, Gemini's default low media resolution downsamples video frames to 70 tokens each, and phase stills are downscaled to 768 px, so high video bitrates add no review fidelity.
3. **Recovery from aggressive trimming (`REC-3`, `REC-6`):** Re-encoding to trim adds latency and failure modes, while immediately deleting the untrimmed recording loses missed reps if set localization trims too tightly (as observed on real deadlift and RDL workouts).

## Decision

We will enforce one canonical time base and an upload-optimized, zero-transcode default recording pipeline:

1. **Canonical `t_rec` time base (`REC-4`, `CAM-5`):** We will persist all database timestamps (phase boundaries, fault moments, cue logs, snippet bounds, and AI rep times) strictly in raw recording time `t_rec` aligned to MP4 frame 0 (`RecordingClockAligner`). Conversions to clip time (`t_clip = t_rec - trim_start`) or rest-compressed upload time (`t_up`) will happen exclusively at the Gemini request/response boundary and the snippet/still cutter (`RecordingTimeMapping`).
2. **Record once in upload format (`CAM-3`, `GEM-18`):** We will default `VideoCapture` to `1280×720` at 30 fps H.264 with an explicit `2.5 Mbps` target bitrate (~18.75 MB/min) and audio off, uploading the trimmed clip directly without transcoding. Higher-quality recording (`1080p30` with proxy transcoding) remains an opt-in setting.
3. **Sync-frame trimming (`REC-2`, `REC-3`) and 24-hour untrimmed retention (`REC-6`):** We will localize the active set via `SetLocalizer` (anchored on the full span of start-posture sightings, not just counted reps, with extended tail padding when trailing setup posture appears), trim without re-encoding via Media3 `Transformer` (`setStartsAtKeyFrame(true)`), record the exact sync-frame `trimmed_start` offset, and retain the untrimmed recording beside the trimmed clip for 24 hours (deleting every copy atomically whenever the user deletes a set or video, `M_DEL1`/`M_DEL1B`).

## Status

Accepted

## Consequences

- **Positive:** Walk-in lengths of 0 s, 15 s, and 90 s produce identical rep timestamps, phase stills, and snippet frames (`REC-7`), and re-analyzing or re-measuring a trimmed clip maps `t_rec` cleanly to clip offsets (`REC-5`).
- **Positive:** Default 720p30@2.5 Mbps clips trim in under a second without re-encoding and upload in ~8–15 s on typical gym Wi-Fi, keeping debrief delivery inside a lifter's rest period.
- **Positive:** Aligning live pose timestamps to MP4 frame 0 (`M_START1`) removes the ~0.24 s lag between live skeletons/bottom stills and the video stream, and retaining untrimmed recordings for 24 hours allowed live recovery of clipped deadlift/RDL sets without re-recording.
- **Negative:** Sync-frame cuts can start up to one GOP (~1 s) earlier than requested, requiring every consumer to consult the persisted `trimmed_start` rather than assuming zero.
- **Negative:** Retaining untrimmed files for 24 hours roughly doubles short-term storage (~38 MB/min) and required careful coordination with orphan-recording recovery so deleted sets are never re-imported and billed again (`M_DEL1`, `M_DEL1B`).
- **Negative:** Default 720p@2.5 Mbps video has slightly lower visual fidelity for human playback than native 1080p, though still sufficient for 768 px phase stills and 270–360p plate tracking.

## References

- [PRD Sections 5.1, 5.4, 9.1 (`CAM-3`, `CAM-5`, `REC-1`..`REC-7`, `GEM-18`)](../PRD.md)
- [TimeBase.kt](../../core/src/main/kotlin/com/example/formcoach/core/time/TimeBase.kt)
- [RecordingClockAligner.kt](../../core/src/main/kotlin/com/example/formcoach/core/time/RecordingClockAligner.kt)
- [SetLocalizer.kt](../../core/src/main/kotlin/com/example/formcoach/core/state/SetLocalizer.kt)
- [VideoProcessor.kt](../../app/src/main/java/com/example/formcoach/pipeline/VideoProcessor.kt)
- Milestones [M_DEL1](../milestones/M_DEL1.md), [M_DEL1B](../milestones/M_DEL1B.md), [M_TRIM1](../milestones/M_TRIM1.md), [M_START1](../milestones/M_START1.md)
