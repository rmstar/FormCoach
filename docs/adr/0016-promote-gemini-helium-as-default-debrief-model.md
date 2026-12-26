# ADR 16: Promote `gemini-helium` as the Default Post-Set Debrief Model

Date: 2026-12-25

## Context

FormCoach's post-set multimodal coaching debrief previously defaulted to `gemini-4-carbon` (`LOW` thinking), whose Standard-tier pricing doubled on 2026-12-01 to `$4.00 / 1M` input tokens and `$20.00 / 1M` output tokens (averaging `$0.186/set` on the single-copy ~40.8k-token prompt introduced in [ADR 12](./0012-single-copy-system-prompt-and-cache-write-opt-out.md)). Under [ADR 15](./0015-four-stage-roadmap-to-distilled-on-device-form-review.md), switching off `gemini-4-carbon` required completing Stage 1 blind per-rep human fault annotations on the 14 benchmark sets so candidate models could be evaluated on real fault precision and recall rather than rep counts alone.

In December 2026, two lower-cost multimodal tiers priced at `$1.50 / 1M` input and `$7.50 / 1M` output (`62.5%` lower list rates than Carbon) were benchmarked head-to-head against `gemini-4-carbon`, `gemini-4-neon`, and `gemini-3.8-flash` on the exact 14 ground-truth benchmark sets using the production single-copy prompt (`8 fps` video + `MEDIUM` phase stills + `cacheControl: OFF`) and scored against completed Stage 1 human per-rep fault labels (`14/14` sets annotated, `18` scorable catalog fault positives, `4` clean sets):

- **`gemini-helium` (`LOW` thinking):** `14/14` (100%) exact rep count (including `6/6` on hard occluded/phone-wrong sets vs `2/6` / `10/14` for Carbon `LOW`), `14/14` exact lift, `12/14` exact variant, `0` busy (`429`/`503`) errors across `14` calls, median `18.2 s` TTFS / `21.4 s` total latency (vs Carbon's `17.2 s` / `28.2 s`), highest fault F1 (`40.0%` — Precision `31.2%`, Recall `55.6%`, `3` AI-originated false positives) vs Carbon `LOW` (`36.0%` F1 — Precision `28.1%`, Recall `50.0%`, `5` AI-originated false positives), at **`$0.0769/set`** uncached (`$0.0733` billed) — **`59%` cheaper** than Carbon (`$0.1863/set`).
- **`gemini-helium` (`MEDIUM` thinking):** `14/14` exact rep count, `0` busy errors, `0` retries, faster median latency (`15.7 s` TTFS / `19.1 s` total, tighter `93 s` max tail vs one `143 s` tail outlier on `LOW`), tying Carbon `LOW` on fault F1 (`36.0%`) at `$0.0918/set` (`51%` cheaper than Carbon).
- **`gemini-4-hydrogen` (`LOW` & `MEDIUM`):** `0/28` completed (`84/84` HTTP `503 UNAVAILABLE` under high demand), making Hydrogen unsuitable as a primary debrief model.
- **`gemini-4-neon` (`LOW`):** `100%` rep counts on completed calls, but `22` busy hits (`7` failed after retries) and lower fault F1 (`31.2%`) at `$0.161/set`.

Existing device installations previously persisted `"debriefModelId": "gemini-4-carbon"` implicitly into DataStore via `encodeDefaults = true` even when the user never customized the model field in Settings.

## Decision

We will promote `gemini-helium` (`LOW` thinking) to `ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID` for post-set deep debriefs, while keeping `gemini-4-carbon` selectable in Settings and priced accurately in `GeminiPrices`.

To upgrade existing installations cleanly without overriding deliberate user choices, we will add `ModelAndAppSettings.debriefModelUserSelected` (default `false`, set `true` whenever the lifter edits the Deep Debrief Model ID field in Settings) and migrate implicitly stored `"gemini-4-carbon"` (alongside retired `"gemini-4-argon"`) to `"gemini-helium"` in `SettingsRepository.appSettingsFlow` while preserving explicit user overrides.

## Status

Accepted

## Consequences

- **Positive:** Cuts default cloud debrief spend by roughly `59%` (`$0.186 → $0.077/set` on typical 40.8k-token sets), improves rep-counting reliability on occluded sets (`14/14` vs `10/14`), improves fault F1 (`40.0%` vs `36.0%`), and reduces median total completion latency (`21.4 s` vs `28.2 s`) with zero observed `503` capacity rejections.
- **Positive:** Existing installs receive the lower-cost default automatically on upgrade without losing custom model selections made explicitly in Settings.
- **Negative:** `gemini-helium` (`LOW`) exhibited one long tail latency outlier (`143 s` on a single 3-rep deadlift set) and slightly fewer exact lift-variation tags (`12/14` vs Carbon's `13/14`). Lifters can still switch back to `gemini-4-carbon` or raise `thinkingLevel` to `MEDIUM` in Settings at any time.
- **Operational:** Stage 1 scoring also exposed that `78–86%` of false positives across all models were echoed from the phone's own deterministic `fault_flags` under the authoritative `GROUND TRUTH RULE`; prompt-independence experiments run separately on `gemini-helium` without altering this model-selection decision.

## References

- [ADR 12 — Single-copy system prompt and cache-write opt-out](./0012-single-copy-system-prompt-and-cache-write-opt-out.md)
- [ADR 15 — Four-stage roadmap to distilled on-device form review](./0015-four-stage-roadmap-to-distilled-on-device-form-review.md)
- [PRD `GEM-1`, `GEM-8`, Appendix E](../PRD.md)
- [Milestone `M_HELIUM1`](../milestones/M_HELIUM1.md)
- `core/src/main/kotlin/com/example/formcoach/core/config/Thresholds.kt`
- `app/src/main/java/com/example/formcoach/data/settings/SettingsRepository.kt`
