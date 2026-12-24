# ADR 12: Single-Copy System Prompt and Cache-Write Opt-Out (`cacheControl: OFF`)

Date: 2026-12-12

## Context

Under [ADR 7](./0007-duplicated-static-coaching-prefix-for-implicit-caching.md), FormCoach sent its fixed coaching instructions twice (in `systemInstruction` and again in `contents[0].parts`) and padded them with 18 verbatim copies of one worked example to clear a 6,144-token implicit caching threshold.

Empirical measurements across 107 real Carbon reviews on the phone and 173 controlled cost-study calls revealed that the assumptions behind ADR 7 did not hold:

- **Implicit caching did not earn discounts on normal sets:** Only 2 of 107 real reviews (both retries of an identical set) and 0 of 173 distinct cost-study calls received cached tokens, because each normal workout review contains a unique video and kinematic payload.
- **High wasted token overhead:** The duplicated, 18×-padded coaching text consumed ~29,300 input tokens per review (~48% of total input), whereas sending the full coaching specification once with a single worked example uses ~8,900 tokens (~20,400 tokens saved per review, with zero coaching rules removed).
- **Pricing shifts:** On Dec 1, 2026, `gemini-4-carbon` doubled from \$2.00/\$10.00 to \$4.00/\$20.00 per 1M input/output tokens, raising a typical review from ~\$0.14 to ~\$0.28. Furthermore, Google's Gemini 4 caching policy announced a **1.25× input surcharge on implicit cache writes starting Jan 12, 2027** for unique-prompt workloads unless requests explicitly opt out (`"cacheControl": {"mode": "OFF"}`).
- **Stale cost accounting (`GEM-8`):** Hard-coded November prices caused the app's Usage ledger to under-report December spend by half.

## Decision

We will supersede [ADR 7](./0007-duplicated-static-coaching-prefix-for-implicit-caching.md) and optimize both request layout and cost accounting (`M_PRICE1`, `M_COST1`):

1. **Opt out of implicit cache writes on every Gemini request (`GEM-19`):** We will serialize top-level `"cacheControl": {"mode": "OFF"}` on all debrief, Ask AI follow-up, cloud plate-locator, and post-rep enrichment requests to avoid the Jan 12, 2027 1.25× cache-write surcharge.
2. **Send the fixed coaching specification once (`GEM-19`):** We will keep every coaching rule, lift guide, fault definition, and exactly one worked example in `GeminiContract.buildStaticCoachingPrefix()`, placed strictly in `systemInstruction` and never duplicated in `contents[0].parts`.
3. **Dated standard-tier price table (`GEM-8`):** We will compute estimates and actual costs through a pure-Kotlin dated price table (`GeminiPrices`) keyed by model and request date (Pacific time), pricing unknown models conservatively as `gemini-4-carbon`.
4. **Same-day single previous-set continuity (`S2S-1`..`S2S-3`):** Rather than sending up to 3 earlier reviews from arbitrary days/variations twice, we will attach at most one previous set (same lift, variation, calendar day, load, within `gemPreviousSetMaxGapMin`) once in the set context.

## Status

Accepted (supersedes [ADR 7](./0007-duplicated-static-coaching-prefix-for-implicit-caching.md)).

## Consequences

- **Positive:** Cuts ~20,400 input tokens per review (~30% input reduction, saving ~\$0.08 per Carbon review at December rates) with zero coaching rules removed; live gym reviews dropped to ~\$0.14–\$0.20 (31k–46k input tokens).
- **Positive:** Verified live against Google's `v1beta` endpoint (HTTP 200 on Carbon, Hydrogen, and Flash; HTTP 400 on invalid mode), insulating FormCoach from the Jan 12, 2027 1.25× cache-write surcharge.
- **Positive:** Usage totals accurately reflect dated pricing across Carbon, Hydrogen, Neon, and Flash transitions.
- **Negative:** If Google changes Gemini pricing or cache-control semantics again, `GeminiPrices` requires a new app build because rates are compile-time constants rather than fetched from a backend.
- **Negative:** Even with `"cacheControl": {"mode": "OFF"}`, Google may still serve cached reads against an already-populated cache on rapid identical retries, so repeat-call billing can still occasionally show cached tokens.

## References

- [PRD Sections 9.1 (`GEM-8`, `GEM-19`), 9.8 (`S2S-1`..`S2S-4`), Appendix E](../PRD.md)
- [GeminiContract.kt](../../core/src/main/kotlin/com/example/formcoach/core/gemini/GeminiContract.kt)
- [GeminiPrices.kt](../../core/src/main/kotlin/com/example/formcoach/core/gemini/GeminiPrices.kt)
- [PreviousSetRule.kt](../../core/src/main/kotlin/com/example/formcoach/core/gemini/PreviousSetRule.kt)
- [GeminiClient.kt](../../app/src/main/java/com/example/formcoach/gemini/GeminiClient.kt)
- [ADR 7: Duplicated Static Coaching Prefix (Superseded)](./0007-duplicated-static-coaching-prefix-for-implicit-caching.md)
- Milestones [M_S2S1](../milestones/M_S2S1.md), [M_PRICE1](../milestones/M_PRICE1.md), [M_COST1](../milestones/M_COST1.md)
