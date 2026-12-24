# ADR 1: Hybrid On-Device Deterministic Live Coaching with Post-Set Cloud Multimodal Review

Date: 2026-11-08

## Context

FormCoach coaches a solo lifter performing heavy barbell lifts (deadlift, back squat, bench press, overhead press) with a phone on a tripod 2.5–4 m away. Two distinct coaching loops impose conflicting requirements on latency, visual fidelity, offline reliability, and trustworthiness:

1. **Real-time coaching (setup and between-rep cues):** A barbell concentric phase lasts roughly 0.8–3 s, and setup adjustments require spoken cues within ≤ 300 ms from camera frame to audio start (`G2`, `NFR-1`). Gym environments frequently have poor or no cellular signal (`G5`, `NFR-7`), and false or hallucinated instructions under load are unsafe and erode trust (`G3`, `CUE-7`).
2. **Post-set debrief and visual-only fault assessment:** Several high-value coaching faults—such as lumbar flexion (`DL-12`), knee valgus from a side angle (`SQ-8`), butt wink (`SQ-9`), grip/foot nuances, and longitudinal narrative continuity—cannot be derived from 33 surface pose landmarks alone (`Section 0 #4`, `Section 17`). Between working sets, however, a 30–90 s rest window is normal, so higher latency is acceptable.

Two single-stack alternatives were evaluated and rejected for v1:

- **Cloud streaming (Gemini Live API):** Caps video ingestion at ~1 frame per second, limits audio+video context to roughly 2 minutes without compression, cycles WebSocket sessions at ~10 minutes, requires continuous network connectivity, and does not host the flagship reasoning model. At 1 fps, a 1-second early hip rise cannot be observed or cued in time.
- **On-device VLM / LLM (Gemma 3n via LiteRT-LM, Gemini Nano via AICore, or 2B-class quantized VLMs):** Requires 1–2.5 GB of model storage and several GB of RAM while competing thermally with CameraX, H.264 video encoding, and pose inference; answers over a handful of frames still take 2–6 s (too slow for mid-rep coaching) and exhibit weak fine spatial/temporal precision on subtle lifting faults, risking confident wrong advice.

## Decision

We will split FormCoach into two decoupled analysis tiers:

1. **Live loop (`L1`, strictly on-device):** We will run deterministic pose-landmark geometry, state machines, biomechanical rules, and cue arbitration locally on the phone with pre-synthesized audio (`SoundPool`) and zero cloud dependencies.
2. **Post-set debrief (`L3`, cloud multimodal):** We will send the trimmed set video, exact-frame phase stills, and authoritative on-device kinematic JSON to a cloud Gemini reasoning model asynchronously after the set ends (with an optional post-rep Flash enrichment path, `L2`, off by default). Gemini will explain, prioritize, and visually inspect faults that landmarks cannot measure, while never overwriting measured numbers ("numbers from the rules engine, words from Gemini").

We will exclude both the Gemini Live API and on-device VLMs from v1.

## Status

Accepted

## Consequences

- **Positive:** Live coaching meets the ≤ 300 ms latency target, operates completely offline in airplane mode or basement gyms, incurs zero per-frame API cost, and has zero hallucination risk during lifts.
- **Positive:** Post-set debriefs leverage full-set visual context, detect visual-only faults (`DL-12`, `SQ-8`, `SQ-9`, `BP-8`, `BP-9`), and provide structured explanations, drills, and set-to-set continuity while the lifter rests.
- **Positive:** Separating live rules from cloud narratives allows Milestone 1 (record → debrief) to be validated on real lifts before live coaching complexity is layered on, and creates a stored corpus of videos, landmarks, and reviews for future on-device model distillation ([ADR 15](./0015-four-stage-roadmap-to-distilled-on-device-form-review.md)).
- **Negative:** Maintaining two analysis pipelines introduces reconciliation complexity whenever on-device tracking and cloud visual inspection disagree on rep counts, lift type, or form faults ([ADR 8](./0008-three-counter-rep-reconciliation-and-precision-over-recall-gate.md)).
- **Negative:** Post-set reviews incur recurring cloud API costs and 30–90 s network latency when online, and degrade to rules-only summaries when offline.
- **Negative:** On-device live coaching is restricted to geometric faults measurable from 2D/3D pose landmarks under good visibility; visual-only faults cannot be cued live in v1.

## References

- [PRD Section 0 & Section 4](../PRD.md) (`G2`, `G3`, `G5`, `NFR-1`, `NFR-7`, `CUE-7`)
- [LiveCoachingSession.kt](../../core/src/main/kotlin/com/example/formcoach/core/live/LiveCoachingSession.kt)
- [OfflinePosePass.kt](../../app/src/main/java/com/example/formcoach/pipeline/OfflinePosePass.kt)
- [ADR 15: Four-Stage Roadmap to Distilled On-Device Form Review](./0015-four-stage-roadmap-to-distilled-on-device-form-review.md)
