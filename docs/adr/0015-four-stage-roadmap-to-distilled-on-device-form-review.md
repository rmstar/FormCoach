# ADR 15: Four-Stage Roadmap from Cloud Flagship Review to Distilled On-Device Form Review

Date: 2026-11-29

## Context

FormCoach's flagship post-set review (`gemini-4-carbon`) delivers strong narrative coaching and visual fault detection, but even after prompt optimization ([ADR 12](./0012-single-copy-system-prompt-and-cache-write-opt-out.md)) it costs ~\$0.15–\$0.22 per set (~\$25–\$35/month at 160 sets/month), depends on network connectivity, and takes 25–90 s to complete.

Meanwhile, two constraints prevent jumping straight to a cheaper cloud model or an on-device model today:

1. **No human-checked fault ground truth yet:** Rep-count accuracy is measured (`71` confirmed sets in `eval/ground_truth.json`), but fault-detection precision and recall across model settings (`Carbon` vs. `Flash`, lean media vs. full media, `LOW` vs. `MEDIUM` thinking) cannot be scored until human per-rep fault labels exist. Training a student model on unverified teacher outputs would simply distill the teacher's false positives.
2. **Data-volume and format limits on cheaper models:** In controlled testing on the 14 evaluation sets, untuned `gemini-3.8-flash` failed rep counting on occluded sets (`2/8`), occasionally emitted fault IDs from the wrong lift, and supervised video fine-tuning requires hundreds of labelled examples (and runs on Vertex AI rather than the Gemini Developer API).

At the same time, FormCoach's long-term north star (`PRD Section 18`) is for set analysis—rep counting, timing, and form findings across camera angles and gyms—to run primarily on-device, invoking cloud Gemini only for rare uncertain sets.

## Decision

We will follow a strict four-stage progression (the project's Plan of Record) before replacing or distilling the cloud review model:

1. **Stage 1 — Human-label the ground-truth test sets:** Collect blind per-rep fault labels on the 14 benchmark sets (and optional Nov 28 sets) via the offline labelling pack/web app (`DEV-8`), enabling zero-cost fault-accuracy scoring across ~135 already-recorded cloud runs.
2. **Stage 2 — Make on-device rep counting, plate tracking, and data capture reliable without tuning:** Harden offline plate tracking, rep reconciliation, live coaching, and clean retention of videos, landmarks, AI reports, and per-issue thumbs feedback (`DEV-7`, `DEV-12`) so the phone no longer relies on cloud models for counting or bar speed and builds a clean training corpus.
3. **Stage 3 — Fine-tune a Flash-class model (~300 labelled sets):** Once ~300 labelled sets accumulate (combining teacher Carbon outputs with owner ground-truth and thumbs corrections), fine-tune a Flash-class video model and gate promotion against Carbon on the human-labelled test set.
4. **Stage 4 — Distill an on-device student model:** Train a compact on-device model (Stage A: tiny temporal GRU/1D-CNN/transformer over phase-normalized pose/plate time series running in < 5 ms on CPU; Stage B: compact mobile video/keyframe network exported to LiteRT for visual-only faults) and promote each fault detector only when its held-out precision exceeds the deterministic rule it replaces.

## Status

Accepted

## Consequences

- **Positive:** Prevents premature optimization (such as switching to untuned Flash or an unvalidated on-device VLM that degrades coaching trustworthiness) and ensures every future model change is gated by human-checked fault labels.
- **Positive:** Explains why FormCoach invests in retaining full workout media, raw landmark streams, AI reports, `ai_rep_times`/`ai_lifter_box` labels (`FB-8`), and raw `feedback` rows even on unmute (`M_FB1`).
- **Positive:** Stage 2 improvements (offline D-FINE plate tracking, three-counter reconciliation, prompt deduplication) already cut reliance on cloud counting and reduced per-review spend by ~30% while Stage 1 labelling is prepared.
- **Negative:** Cloud Carbon spend continues during Stages 1 and 2 until enough human-labelled sets accumulate to validate cheaper or distilled models.
- **Negative:** Progress past Stage 2 is gated on manual owner labelling effort (Stage 1) and later requires introducing Google Cloud / Vertex AI training pipelines outside the purely local v1 Android app.

## References

- [PRD Section 4.3, Section 18 (Backlog — North Star & Distilled Fault Model), Section 19](../PRD.md)
- [Saved-Set Regression Eval README](../../eval/README.md)
- [ADR 1: Hybrid On-Device Live Coaching and Cloud Post-Set Review](./0001-hybrid-on-device-live-and-cloud-post-set-architecture.md)
- [ADR 12: Single-Copy System Prompt and Cache-Write Opt-Out](./0012-single-copy-system-prompt-and-cache-write-opt-out.md)
